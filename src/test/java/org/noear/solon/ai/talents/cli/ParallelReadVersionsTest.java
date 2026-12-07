package org.noear.solon.ai.talents.cli;

import com.udata.harness.common.support.ParallelToolExecution;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class ParallelReadVersionsTest {
    @TempDir Path directory;

    @Test void timedOutReadCannotReplaceKnownFileVersionEvenWhenItFinishesLater() throws Exception {
        Path file = Files.createFile(directory.resolve("source.txt"));
        SessionFileVersions versions = new SessionFileVersions();
        versions.remember("session", file, "known");
        CountDownLatch release = new CountDownLatch(1), exited = new CountDownLatch(1);
        try (ParallelToolExecution scheduler = new ParallelToolExecution(2, 1, 2, 80)) {
            try {
                scheduler.execute(Collections.singletonList(() -> {
                    try {
                        while (true) {
                            try { release.await(); break; } catch (InterruptedException ignored) { }
                        }
                        versions.remember("session", file, "late");
                        return "late";
                    } finally { exited.countDown(); }
                }), () -> false, index -> {}, (index, outcome) -> {
                    assertInstanceOf(TimeoutException.class, outcome.error);
                    outcome.commit();
                });
            } finally { release.countDown(); }
            assertTrue(exited.await(2, TimeUnit.SECONDS));
            assertEquals("known", versions.expected("session", file, null));
            scheduler.execute(Collections.singletonList(() -> {
                versions.remember("session", file, "accepted");
                return "accepted";
            }), () -> false, index -> {}, (index, outcome) -> {
                assertNull(outcome.error);
                assertEquals("known", assertDoesNotThrow(() -> versions.expected("session", file, null)));
                outcome.commit();
            });
            assertEquals("accepted", versions.expected("session", file, null));
        }
    }
}
