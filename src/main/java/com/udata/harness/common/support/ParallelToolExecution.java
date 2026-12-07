package com.udata.harness.common.support;

import org.noear.solon.ai.agent.react.AbsReActInterceptor;
import org.noear.solon.ai.agent.react.ReActInterceptor;
import org.noear.solon.ai.agent.react.ReActTrace;
import org.noear.solon.ai.agent.react.intercept.ToolRetryInterceptor;
import org.noear.solon.ai.chat.interceptor.ToolChain;
import org.noear.solon.ai.chat.interceptor.ToolInterceptor;
import org.noear.solon.ai.chat.interceptor.ToolRequest;
import org.noear.solon.ai.chat.talent.AbsTalent;
import org.noear.solon.ai.chat.tool.FunctionTool;
import org.noear.solon.annotation.Component;
import org.noear.solon.annotation.Destroy;
import org.noear.solon.annotation.Inject;
import org.noear.solon.core.util.RankEntity;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Shared bounded pool; only explicitly registered tool instances may run concurrently.
 * Lifecycle callbacks, deferred state changes and observations stay on the calling thread.
 */
@Component
public class ParallelToolExecution extends AbsReActInterceptor implements AutoCloseable {
    private static final Set<String> READ_TOOLS = new HashSet<>(Arrays.asList("read", "ls", "glob", "grep"));
    private static final ThreadLocal<List<Runnable>> COMMITS = new ThreadLocal<>();
    private final Map<FunctionTool, Boolean> trusted = Collections.synchronizedMap(new WeakHashMap<>());

    @Inject("${agent.tools.parallel.enabled:true}") private boolean enabled = true;
    @Inject("${agent.tools.parallel.max-per-batch:4}") private int maxPerBatch = 4;
    @Inject("${agent.tools.parallel.global-workers:16}") private int globalWorkers = 16;
    @Inject("${agent.tools.parallel.queue-capacity:64}") private int queueCapacity = 64;
    @Inject("${agent.tools.parallel.timeout-ms:60000}") private long timeoutMs = 60000;
    private volatile ThreadPoolExecutor executor;
    private boolean closed;

    public ParallelToolExecution() { }

    public ParallelToolExecution(int maxPerBatch, int globalWorkers, int queueCapacity, long timeoutMs) {
        this.maxPerBatch = maxPerBatch;
        this.globalWorkers = globalWorkers;
        this.queueCapacity = queueCapacity;
        this.timeoutMs = timeoutMs;
    }

    /** Register application-owned implementations, never names supplied by MCP/providers. */
    public <T extends AbsTalent> T register(T talent) {
        for (FunctionTool tool : talent.getTools(null)) {
            if (READ_TOOLS.contains(tool.name())) trusted.put(tool, Boolean.TRUE);
        }
        return talent;
    }

    public boolean allows(FunctionTool tool) {
        return enabled && isEnabled() && maxPerBatch > 1 && tool != null
                && READ_TOOLS.contains(tool.name()) && trusted.containsKey(tool);
    }

    /** Unknown around-tool interceptors may own mutable state: keep their entire batch serial. */
    public boolean supports(ReActTrace trace) {
        if (!enabled || !isEnabled() || maxPerBatch < 2) return false;
        for (RankEntity<ReActInterceptor> item : trace.getOptions().getInterceptors()) {
            if (!item.target.isEnabled()) continue;
            try {
                Class<?> owner = item.target.getClass().getMethod("interceptTool", ToolRequest.class, ToolChain.class)
                        .getDeclaringClass();
                if (owner != ToolInterceptor.class && owner != ToolRetryInterceptor.class) return false;
            } catch (NoSuchMethodException e) {
                return false;
            }
        }
        // Approved/resumed batches retain the original serial lifecycle.
        return trace.getContext().data().keySet().stream().noneMatch(key -> key.startsWith("_hitl_applied_"));
    }

    @Override public void onReasonStart(ReActTrace trace, StringBuilder systemPrompt) {
        if (enabled && isEnabled() && maxPerBatch > 1) systemPrompt.append(
                "\nIndependent read/ls/glob/grep calls in one response may execute concurrently. "
                + "Supply complete arguments for every call. If a read needs paths or line numbers from grep, "
                + "wait for grep results and issue the read in the next turn. Mutating and unknown tools execute in order.\n");
    }

    /** Reads record versions only after the coordinator accepts a result; cancelled workers cannot change them. */
    public static void commitWhenAccepted(Runnable change) {
        List<Runnable> commits = COMMITS.get();
        if (commits == null) change.run();
        else commits.add(change);
    }

    public static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("Tool execution interrupted");
    }

    private synchronized ThreadPoolExecutor pool() {
        if (closed) throw new RejectedExecutionException("Parallel tool executor is closed");
        if (executor == null) {
            AtomicInteger sequence = new AtomicInteger();
            executor = new ThreadPoolExecutor(Math.max(1, globalWorkers), Math.max(1, globalWorkers),
                    0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(Math.max(1, queueCapacity)), runnable -> {
                        Thread thread = new Thread(runnable, "parallel-tool-" + sequence.incrementAndGet());
                        thread.setDaemon(true);
                        return thread;
                    }, new ThreadPoolExecutor.AbortPolicy());
        }
        return executor;
    }

    /** Completion callbacks run in completion order; callers retain original indices for model history.
     * At most maxPerBatch jobs are admitted per invocation, including jobs waiting in the shared queue.
     */
    public <T> void execute(List<Callable<T>> jobs, BooleanSupplier cancelled,
                            Consumer<Integer> started, BiConsumer<Integer, Outcome<T>> completed) {
        Map<Future<Outcome<T>>, Pending> pending = new LinkedHashMap<>();
        BlockingQueue<Future<Outcome<T>>> finished = new LinkedBlockingQueue<>();
        int next = 0;
        try {
            while (next < jobs.size() || !pending.isEmpty()) {
                checkCancelled(cancelled);
                while (next < jobs.size() && pending.size() < Math.max(1, maxPerBatch)) {
                    checkCancelled(cancelled);
                    final int index = next++;
                    final long submitted = System.nanoTime();
                    FutureTask<Outcome<T>> future = new FutureTask<Outcome<T>>(() -> invoke(jobs.get(index), submitted)) {
                        @Override protected void done() { finished.add(this); }
                    };
                    try {
                        pool().execute(future);
                        pending.put(future, new Pending(index, submitted));
                        started.accept(index);
                    } catch (RejectedExecutionException error) {
                        // Bounded overload is explicit, never CallerRuns (which could exceed the global limit).
                        started.accept(index);
                        completed.accept(index, Outcome.failure(error, 0));
                    }
                }
                if (pending.isEmpty()) continue;
                Future<Outcome<T>> ready = finished.poll(25, TimeUnit.MILLISECONDS);
                checkCancelled(cancelled);
                if (ready != null) {
                    Pending call = pending.remove(ready);
                    if (call != null) {
                        Outcome<T> outcome = ready.get();
                        if (outcome.durationMs >= Math.max(1, timeoutMs)) {
                            outcome = Outcome.failure(new TimeoutException("Parallel tool timed out"), outcome.durationMs);
                        }
                        completed.accept(call.index, outcome);
                    }
                }
                long now = System.nanoTime();
                Iterator<Map.Entry<Future<Outcome<T>>, Pending>> iterator = pending.entrySet().iterator();
                while (iterator.hasNext()) {
                    Map.Entry<Future<Outcome<T>>, Pending> entry = iterator.next();
                    long elapsed = TimeUnit.NANOSECONDS.toMillis(now - entry.getValue().submitted);
                    if (elapsed >= Math.max(1, timeoutMs)) {
                        entry.getKey().cancel(true);
                        iterator.remove();
                        completed.accept(entry.getValue().index,
                                Outcome.failure(new TimeoutException("Parallel tool timed out"), elapsed));
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Tool batch interrupted");
        } catch (ExecutionException e) {
            throw new IllegalStateException("Parallel tool worker failed", e.getCause());
        } finally {
            for (Future<?> future : pending.keySet()) future.cancel(true);
            ThreadPoolExecutor current = executor;
            if (current != null) current.purge();
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean())
            throw new CancellationException("Tool batch cancelled");
    }

    private static <T> Outcome<T> invoke(Callable<T> job, long submitted) {
        List<Runnable> commits = new ArrayList<>();
        COMMITS.set(commits);
        try {
            return new Outcome<>(job.call(), null,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - submitted), commits);
        } catch (Throwable error) {
            return Outcome.failure(error, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - submitted));
        } finally {
            COMMITS.remove();
        }
    }

    public static final class Outcome<T> {
        public final T value;
        public final Throwable error;
        public final long durationMs;
        private final List<Runnable> commits;
        private Outcome(T value, Throwable error, long durationMs, List<Runnable> commits) {
            this.value = value; this.error = error; this.durationMs = durationMs; this.commits = commits;
        }
        private static <T> Outcome<T> failure(Throwable error, long durationMs) {
            return new Outcome<>(null, error, durationMs, Collections.emptyList());
        }
        public void commit() { for (Runnable change : commits) change.run(); }
    }

    private static final class Pending {
        final int index;
        final long submitted;
        Pending(int index, long submitted) { this.index = index; this.submitted = submitted; }
    }

    @Destroy @Override public synchronized void close() {
        closed = true;
        if (executor != null) executor.shutdownNow();
    }
}
