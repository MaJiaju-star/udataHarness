package com.udata.harness;

import java.io.IOException;

/** Exit when the owning desktop process disappears and its stdin pipe closes. */
final class DesktopLifecycle {
    private DesktopLifecycle() { }

    static void watchParent() {
        String token = System.getenv("UDATA_DESKTOP_TOKEN");
        if (token == null || token.isEmpty()) return;
        Thread watcher = new Thread(() -> {
            try { while (System.in.read() != -1) { /* Parent owns the pipe. */ } }
            catch (IOException ignored) { /* A broken parent pipe also means exit. */ }
            System.exit(0);
        }, "desktop-parent-watch");
        watcher.setDaemon(true);
        watcher.start();
    }
}
