package com.udata.harness.common.support;

import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

class ParallelToolExecutionTest {
    @Test void boundsConcurrencyAndKeepsCallbacksOnCoordinator() {
        try (ParallelToolExecution scheduler = new ParallelToolExecution(2, 8, 16, 5000)) {
            AtomicInteger active = new AtomicInteger(), maximum = new AtomicInteger();
            CyclicBarrier wave = new CyclicBarrier(2);
            Thread coordinator = Thread.currentThread();
            List<Callable<Integer>> jobs = new ArrayList<>();
            List<Integer> completed = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                final int value = i;
                jobs.add(() -> {
                    int count = active.incrementAndGet();
                    maximum.accumulateAndGet(count, Math::max);
                    try { wave.await(2, TimeUnit.SECONDS); return value; }
                    finally { active.decrementAndGet(); }
                });
            }
            scheduler.execute(jobs, () -> false, index -> assertSame(coordinator, Thread.currentThread()),
                    (index, result) -> {
                        assertSame(coordinator, Thread.currentThread());
                        assertNull(result.error);
                        assertEquals(index, result.value.intValue());
                        completed.add(index);
                    });
            assertEquals(2, maximum.get());
            Collections.sort(completed);
            assertEquals(Arrays.asList(0, 1, 2, 3, 4, 5), completed);
        }
    }

    @Test void timeoutDiscardsLateResultAndDeferredStateEvenIfWorkerIgnoresInterrupt() throws Exception {
        try (ParallelToolExecution scheduler = new ParallelToolExecution(2, 2, 4, 80)) {
            CountDownLatch release = new CountDownLatch(1), exited = new CountDownLatch(1);
            AtomicInteger changes = new AtomicInteger();
            List<ParallelToolExecution.Outcome<String>> results = new ArrayList<>();
            Callable<String> stubborn = () -> {
                try {
                    while (true) {
                        try { release.await(); break; } catch (InterruptedException ignored) { }
                    }
                    ParallelToolExecution.commitWhenAccepted(changes::incrementAndGet);
                    return "late";
                } finally { exited.countDown(); }
            };
            try {
                scheduler.execute(Arrays.asList(stubborn, () -> "ok"), () -> false, index -> {},
                        (index, result) -> { results.add(result); result.commit(); });
                assertEquals(2, results.size());
                assertTrue(results.stream().anyMatch(result -> result.error instanceof TimeoutException));
                assertTrue(results.stream().anyMatch(result -> "ok".equals(result.value)));
            } finally { release.countDown(); }
            assertTrue(exited.await(2, TimeUnit.SECONDS));
            assertEquals(0, changes.get());
            assertEquals(2, results.size());
        }
    }

    @Test void cancellationInterruptsRunningJobsAndDoesNotAdmitMore() throws Exception {
        try (ParallelToolExecution scheduler = new ParallelToolExecution(2, 2, 4, 5000)) {
            AtomicBoolean cancelled = new AtomicBoolean();
            CountDownLatch entered = new CountDownLatch(2), interrupted = new CountDownLatch(2);
            AtomicInteger started = new AtomicInteger(), completed = new AtomicInteger();
            List<Callable<String>> jobs = new ArrayList<>();
            for (int i = 0; i < 5; i++) jobs.add(() -> {
                entered.countDown();
                try { new CountDownLatch(1).await(); return "unreachable"; }
                catch (InterruptedException e) { interrupted.countDown(); throw e; }
            });
            ExecutorService caller = Executors.newSingleThreadExecutor();
            try {
                Future<?> run = caller.submit(() -> scheduler.execute(jobs, cancelled::get,
                        index -> started.incrementAndGet(), (index, result) -> completed.incrementAndGet()));
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                cancelled.set(true);
                ExecutionException failure = assertThrows(ExecutionException.class, () -> run.get(2, TimeUnit.SECONDS));
                assertInstanceOf(CancellationException.class, failure.getCause());
                assertTrue(interrupted.await(2, TimeUnit.SECONDS));
                assertEquals(2, started.get());
                assertEquals(0, completed.get());
            } finally { cancelled.set(true); caller.shutdownNow(); }
        }
    }

    @Test void sharedPoolBoundsTwoConcurrentBatchesAndReportsOverload() throws Exception {
        try (ParallelToolExecution scheduler = new ParallelToolExecution(4, 1, 1, 5000)) {
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            AtomicInteger active = new AtomicInteger(), maximum = new AtomicInteger(), rejected = new AtomicInteger();
            Callable<String> job = () -> {
                maximum.accumulateAndGet(active.incrementAndGet(), Math::max);
                entered.countDown();
                try { release.await(); return "ok"; } finally { active.decrementAndGet(); }
            };
            ExecutorService callers = Executors.newFixedThreadPool(2);
            try {
                Future<?> first = callers.submit(() -> scheduler.execute(Collections.singletonList(job),
                        () -> false, index -> {}, (index, result) -> {}));
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                CountDownLatch overloaded = new CountDownLatch(1);
                Future<?> second = callers.submit(() -> scheduler.execute(Arrays.asList(job, job, job),
                        () -> false, index -> {}, (index, result) -> {
                            if (result.error instanceof RejectedExecutionException) {
                                rejected.incrementAndGet(); overloaded.countDown();
                            }
                        }));
                assertTrue(overloaded.await(2, TimeUnit.SECONDS));
                release.countDown();
                first.get(2, TimeUnit.SECONDS); second.get(2, TimeUnit.SECONDS);
                assertEquals(1, maximum.get());
                assertTrue(rejected.get() > 0);
            } finally { release.countDown(); callers.shutdownNow(); }
        }
    }
}
