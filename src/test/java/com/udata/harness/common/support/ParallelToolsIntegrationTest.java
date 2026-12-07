package com.udata.harness.common.support;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.noear.snack4.ONode;
import org.noear.solon.ai.agent.AgentSession;
import org.noear.solon.ai.agent.AgentEvent;
import org.noear.solon.ai.agent.react.task.ToolCallStartEvent;
import org.noear.solon.ai.agent.react.task.ToolCallEndEvent;
import org.noear.solon.ai.agent.react.ReActInterceptor;
import org.noear.solon.ai.agent.react.ReActTrace;
import org.noear.solon.ai.agent.react.intercept.HITL;
import org.noear.solon.ai.agent.react.intercept.HITLDecision;
import org.noear.solon.ai.agent.react.intercept.HITLInterceptor;
import org.noear.solon.ai.agent.react.task.ToolExchanger;
import org.noear.solon.ai.agent.session.InMemoryAgentSession;
import org.noear.solon.ai.annotation.ToolMapping;
import org.noear.solon.ai.chat.ChatConfig;
import org.noear.solon.ai.chat.interceptor.ToolChain;
import org.noear.solon.ai.chat.interceptor.ToolRequest;
import org.noear.solon.ai.chat.message.ChatMessage;
import org.noear.solon.ai.chat.talent.AbsTalent;
import org.noear.solon.ai.chat.tool.ToolResult;
import org.noear.solon.ai.harness.HarnessEngine;
import org.noear.solon.annotation.Param;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

/** Loopback OpenAI model, real Harness and real ActionTask; no external model requests. */
class ParallelToolsIntegrationTest {
    @TempDir Path workspace;

    @Test void grepReadReadOverlapButObservationsKeepCallOrderAndHooksStaySerial() throws Throwable {
        ReadTools tools = new ReadTools();
        tools.entered = new CountDownLatch(3);
        CountDownLatch fastObserved = new CountDownLatch(1), slowObserved = new CountDownLatch(1);
        tools.waitFor.put("grep", slowObserved);
        tools.waitFor.put("slow", fastObserved);
        List<String> completed = new ArrayList<>();
        AtomicReference<Thread> coordinator = new AtomicReference<>();
        ReActInterceptor hooks = new ReActInterceptor() {
            @Override public void onToolCallStart(ReActTrace trace, ToolExchanger call) {
                coordinator.compareAndSet(null, Thread.currentThread());
                assertSame(coordinator.get(), Thread.currentThread());
            }
            @Override public void onToolCallEnd(ReActTrace trace, ToolExchanger call,
                                               ChatMessage observation, Throwable error, long duration) {
                assertSame(coordinator.get(), Thread.currentThread());
                completed.add(call.getToolName() + ":" + call.getArgs().get("path"));
                if ("fast".equals(call.getArgs().get("path"))) fastObserved.countDown();
                if ("slow".equals(call.getArgs().get("path"))) slowObserved.countDown();
            }
        };
        try (Fixture fixture = new Fixture(tools, true, hooks,
                call("g", "grep", "grep"), call("r1", "read", "slow"), call("r2", "read", "fast"))) {
            fixture.run();
            assertEquals(3, tools.maximum.get(), "All three independent reads must actually overlap");
            assertEquals(Arrays.asList("read:fast", "read:slow", "grep:grep"), completed);
            assertEquals(Arrays.asList("g", "r1", "r2"), fixture.observationIds());
            assertEquals(Arrays.asList("grep", "slow", "fast"), fixture.observationContents());
            assertEquals(2, fixture.requests.size());
        }
    }

    @Test void writesSplitReadGroupsAndCannotOvertakeThem() throws Throwable {
        ReadTools tools = new ReadTools();
        tools.barriers = true;
        try (Fixture fixture = new Fixture(tools, true, null,
                call("a", "read", "before-a"), call("b", "read", "before-b"),
                call("w", "write", "write"),
                call("c", "grep", "after-a"), call("d", "read", "after-b"))) {
            fixture.run();
            assertEquals(2, tools.maximum.get());
            assertEquals(1, tools.writes.get());
            assertEquals(Arrays.asList("before-a", "before-b", "write", "after-a", "after-b"),
                    fixture.observationContents());
            assertTrue(tools.failures.isEmpty(), tools.failures.toString());
        }
    }

    @Test void unregisteredSameNameToolsAndDisabledParallelismStaySerial() throws Throwable {
        for (boolean registered : Arrays.asList(false, true)) {
            ReadTools tools = new ReadTools();
            try (Fixture fixture = new Fixture(tools, registered, null,
                    call("a", "read", "a"), call("b", "read", "b"))) {
                if (registered) fixture.scheduler.setEnabled(false);
                fixture.run();
                assertEquals(1, tools.maximum.get());
                assertEquals(Arrays.asList("a", "b"), fixture.observationContents());
            }
        }
    }

    @Test void customAroundToolInterceptorFallsBackToSerial() throws Throwable {
        ReadTools tools = new ReadTools();
        ReActInterceptor interceptor = new ReActInterceptor() {
            @Override public ToolResult interceptTool(ToolRequest request, ToolChain chain) throws Throwable {
                ToolResult result = chain.doIntercept(request);
                return ToolResult.success("wrapped:" + result.getContent());
            }
        };
        try (Fixture fixture = new Fixture(tools, true, interceptor,
                call("a", "read", "a"), call("b", "read", "b"))) {
            fixture.run();
            assertEquals(1, tools.maximum.get());
            assertEquals(Arrays.asList("wrapped:a", "wrapped:b"), fixture.observationContents());
        }
    }

    @Test void oneReadFailureDoesNotLoseSuccessfulSiblingResults() throws Throwable {
        ReadTools tools = new ReadTools();
        tools.entered = new CountDownLatch(3);
        try (Fixture fixture = new Fixture(tools, true, null,
                call("a", "read", "a"), call("bad", "read", "fail"), call("b", "grep", "b"))) {
            fixture.run();
            assertEquals(Arrays.asList("a", "bad", "b"), fixture.observationIds());
            assertEquals("a", fixture.observationContents().get(0));
            assertTrue(fixture.observationContents().get(1).contains("failure"));
            assertEquals("b", fixture.observationContents().get(2));
        }
    }

    @Test void streamEmitsOneStartAndEndPerCallIncludingStructuredErrors() throws Exception {
        ReadTools tools = new ReadTools();
        tools.entered = new CountDownLatch(3);
        try (Fixture fixture = new Fixture(tools, true, null,
                call("g", "grep", "g"), call("a", "read", "a"), call("bad", "read", "fail"))) {
            List<AgentEvent> events = fixture.engine.prompt("Run independent reads")
                    .session(InMemoryAgentSession.of("stream-test")).stream().collectList().block();
            fixture.assertHealthy();
            assertNotNull(events);
            Map<String, Integer> starts = new HashMap<>(), ends = new HashMap<>();
            boolean sawError = false;
            for (AgentEvent event : events) {
                if (event instanceof ToolCallStartEvent)
                    starts.merge(((ToolCallStartEvent) event).getCallId(), 1, Integer::sum);
                if (event instanceof ToolCallEndEvent) {
                    ToolCallEndEvent end = (ToolCallEndEvent) event;
                    ends.merge(end.getCallId(), 1, Integer::sum);
                    if ("fail".equals(end.getArgs().get("path"))) sawError = end.isError();
                }
            }
            assertEquals(3, starts.size()); assertEquals(starts, ends);
            assertTrue(starts.values().stream().allMatch(count -> count == 1));
            assertTrue(sawError);
            assertEquals(3, tools.maximum.get());
            assertEquals(Arrays.asList("g", "a", "bad"), fixture.observationIds());
        }
    }

    @Test void cancellingStreamStopsWorkersWithoutASecondModelRequestOrCompletionHooks() throws Exception {
        ReadTools tools = new ReadTools();
        tools.entered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        tools.waitFor.put("a", release); tools.waitFor.put("b", release);
        AtomicInteger completed = new AtomicInteger();
        ReActInterceptor hooks = new ReActInterceptor() {
            @Override public void onToolCallEnd(ReActTrace trace, ToolExchanger call,
                                               ChatMessage result, Throwable error, long duration) {
                completed.incrementAndGet();
            }
        };
        try (Fixture fixture = new Fixture(tools, true, hooks,
                call("a", "read", "a"), call("b", "read", "b"))) {
            reactor.core.Disposable subscription = fixture.engine.prompt("Read both")
                    .session(InMemoryAgentSession.of("cancel-test")).stream()
                    .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic()).subscribe();
            try {
                assertTrue(tools.entered.await(3, TimeUnit.SECONDS));
                subscription.dispose();
                assertTrue(tools.interrupted.await(3, TimeUnit.SECONDS));
                assertEquals(1, fixture.requests.size());
                assertEquals(0, completed.get());
            } finally { subscription.dispose(); release.countDown(); }
        }
    }

    @Test void timedOutReaderCannotLetALaterWriteRunOrPublishItsLateResult() throws Throwable {
        ReadTools tools = new ReadTools();
        tools.entered = new CountDownLatch(2);
        tools.ignoreInterrupts = true;
        CountDownLatch release = new CountDownLatch(1);
        tools.waitFor.put("slow", release);
        try (Fixture fixture = new Fixture(tools, true, null, 100,
                call("slow", "read", "slow"), call("fast", "read", "fast"), call("w", "write", "write"))) {
            try {
                fixture.run();
                assertEquals(0, tools.writes.get());
                assertEquals(Arrays.asList("slow", "fast", "w"), fixture.observationIds());
                assertTrue(fixture.observationContents().get(0).contains("timed out"));
                assertEquals("fast", fixture.observationContents().get(1));
                assertTrue(fixture.observationContents().get(2).contains("Not executed"));
            } finally { release.countDown(); }
            assertTrue(tools.lateExit.await(2, TimeUnit.SECONDS));
            assertEquals(2, fixture.requests.size());
        }
    }

    @Test void approvalPreflightExecutesNothingAndResumeUsesSerialOriginalBatch() throws Throwable {
        ReadTools tools = new ReadTools();
        HITLInterceptor hitl = new HITLInterceptor().onSensitiveTool("write");
        try (Fixture fixture = new Fixture(tools, true, hitl,
                call("a", "read", "a"), call("b", "read", "b"), call("w", "write", "write"))) {
            AgentSession session = InMemoryAgentSession.of("approval-test");
            fixture.engine.prompt("prepare").session(session).call();
            assertTrue(session.isPending());
            assertEquals(0, tools.executions.get());
            assertEquals(1, HITL.getPendingTasks(session).size());
            for (org.noear.solon.ai.agent.react.intercept.HITLTask task : HITL.getPendingTasks(session))
                HITL.submit(session, task, HITLDecision.approve());
            session.pending(false, null);
            fixture.engine.prompt((String) null).session(session).call();
            fixture.assertHealthy();
            assertFalse(session.isPending());
            assertTrue(HITL.getPendingTasks(session).isEmpty());
            assertEquals(3, tools.executions.get());
            assertEquals(1, tools.maximum.get());
            assertEquals(Arrays.asList("a", "b", "w"), fixture.observationIds());
        }
    }

    public static class ReadTools extends AbsTalent {
        CountDownLatch entered;
        boolean barriers;
        boolean ignoreInterrupts;
        final CountDownLatch lateExit = new CountDownLatch(1);
        final CountDownLatch interrupted = new CountDownLatch(2);
        final CyclicBarrier readWave = new CyclicBarrier(2);
        final AtomicInteger active = new AtomicInteger(), maximum = new AtomicInteger();
        final AtomicInteger executions = new AtomicInteger(), writes = new AtomicInteger(), before = new AtomicInteger();
        final Map<String, CountDownLatch> waitFor = new HashMap<>();
        final List<String> failures = new CopyOnWriteArrayList<>();

        @ToolMapping(name = "read", description = "Test read")
        public ToolResult read(@Param("path") String path) throws Exception { return query(path); }

        @ToolMapping(name = "grep", description = "Test grep")
        public ToolResult grep(@Param("path") String path) throws Exception { return query(path); }

        @ToolMapping(name = "write", description = "Test write")
        public String write(@Param("path") String path) {
            executions.incrementAndGet();
            if (barriers && (active.get() != 0 || before.get() != 2)) failures.add("Write overtook reads");
            writes.incrementAndGet();
            return path;
        }

        private ToolResult query(String path) throws Exception {
            executions.incrementAndGet();
            maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                if (entered != null) {
                    entered.countDown();
                    if (!entered.await(3, TimeUnit.SECONDS)) throw new IllegalStateException("Reads did not overlap");
                }
                if (barriers) {
                    if (path.startsWith("after") && writes.get() != 1) failures.add("Read crossed write barrier");
                    readWave.await(3, TimeUnit.SECONDS);
                    if (path.startsWith("before")) before.incrementAndGet();
                }
                CountDownLatch latch = waitFor.get(path);
                if (latch != null) {
                    if (ignoreInterrupts) {
                        try {
                            while (true) {
                                try { latch.await(); break; } catch (InterruptedException ignored) { }
                            }
                        } finally { lateExit.countDown(); }
                    } else if (!latch.await(3, TimeUnit.SECONDS)) throw new IllegalStateException("No completion callback");
                }
                if ("fail".equals(path)) return ToolResult.error("expected failure");
                return ToolResult.success(path);
            } catch (InterruptedException error) {
                interrupted.countDown();
                throw error;
            } finally { active.decrementAndGet(); }
        }
    }

    private final class Fixture implements AutoCloseable {
        final ParallelToolExecution scheduler;
        final HttpServer server;
        final HarnessEngine engine;
        final List<String> requests = new CopyOnWriteArrayList<>();
        final AtomicReference<Throwable> serverFailure = new AtomicReference<>();

        Fixture(ReadTools tools, boolean registered, ReActInterceptor extra, String... calls) throws Exception {
            this(tools, registered, extra, 5000, calls);
        }

        Fixture(ReadTools tools, boolean registered, ReActInterceptor extra, long timeoutMs, String... calls) throws Exception {
            scheduler = new ParallelToolExecution(4, 8, 16, timeoutMs);
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                try {
                    String body = readBody(exchange.getRequestBody());
                    requests.add(body);
                    boolean first = requests.size() == 1;
                    String message = first ? "{\"role\":\"assistant\",\"content\":null,\"tool_calls\":["
                            + String.join(",", calls) + "]}" : "{\"role\":\"assistant\",\"content\":\"done\"}";
                    String payload = "{\"id\":\"response\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,"
                            + "\"message\":" + message + ",\"finish_reason\":\"" + (first ? "tool_calls" : "stop") + "\"}]}";
                    boolean stream = ONode.ofJson(body).get("stream").getBoolean();
                    if (stream) {
                        ONode delta = ONode.ofJson(message);
                        if (first) {
                            List<ONode> toolCalls = delta.get("tool_calls").getArray();
                            for (int i = 0; i < toolCalls.size(); i++) toolCalls.get(i).set("index", i);
                        }
                        payload = "data: {\"id\":\"response\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,"
                                + "\"delta\":" + delta.toJson() + ",\"finish_reason\":null}]}\n\n"
                                + "data: {\"id\":\"response\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,"
                                + "\"delta\":{},\"finish_reason\":\"" + (first ? "tool_calls" : "stop") + "\"}]}\n\n"
                                + "data: [DONE]\n\n";
                    }
                    byte[] response = payload.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", stream ? "text/event-stream" : "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                } catch (Throwable error) {
                    serverFailure.compareAndSet(null, error);
                    exchange.sendResponseHeaders(500, -1);
                } finally { exchange.close(); }
            });
            server.start();
            ChatConfig model = new ChatConfig();
            model.setName("stub"); model.setModel("stub"); model.setProvider("openai");
            model.setApiUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");
            model.setContextLength(128000L);
            if (registered) scheduler.register(tools);
            engine = HarnessEngine.of(workspace.toString(), ".soloncode")
                    .sessionProvider(InMemoryAgentSession::of).toolsAdd(Collections.emptyList())
                    .modelAdd(model).defaultModel("stub").modelRetries(1).maxTurns(4)
                    .extensionAdd((owner, name, builder) -> {
                        builder.defaultTalentAdd(tools);
                        builder.defaultInterceptorAdd(scheduler);
                        if (extra != null) builder.defaultInterceptorAdd(extra);
                    }).build();
        }

        void run() throws Throwable {
            engine.prompt("Run independent reads").session(InMemoryAgentSession.of("parallel-test")).call();
            assertHealthy();
        }

        void assertHealthy() { assertNull(serverFailure.get()); assertEquals(2, requests.size()); }

        List<String> observationIds() { return toolFields("tool_call_id"); }
        List<String> observationContents() { return toolFields("content"); }
        List<String> toolFields(String field) {
            List<String> values = new ArrayList<>();
            for (ONode message : ONode.ofJson(requests.get(1)).get("messages").getArray()) {
                if ("tool".equals(message.get("role").getString())) values.add(message.get(field).getString());
            }
            return values;
        }
        @Override public void close() { server.stop(0); scheduler.close(); }
    }

    private static String call(String id, String name, String path) {
        return "{\"id\":\"" + id + "\",\"type\":\"function\",\"function\":{\"name\":\"" + name
                + "\",\"arguments\":" + ONode.serialize("{\"path\":\"" + path + "\"}") + "}}";
    }

    private static String readBody(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = input.read(buffer)) >= 0) output.write(buffer, 0, count);
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }
}
