package com.udata.harness.config;

import org.junit.jupiter.api.Test;
import org.noear.solon.core.handle.ContextEmpty;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class DesktopAccessFilterTest {
    private ContextEmpty request(String path, String credential) {
        return new ContextEmpty() {
            @Override public String path() { return path; }
            @Override public String header(String name) { return "X-Desktop-Token".equals(name) ? credential : null; }
        };
    }

    @Test void desktopRejectsMissingOrWrongCredentialsOnEveryApi() throws Throwable {
        for (String path : new String[]{"/api", "/api/health", "/api/chat/stream", "/api/integrations/mcp"}) {
            for (String credential : new String[]{null, "", "wrong"}) {
                ContextEmpty ctx = request(path, credential);
                AtomicBoolean called = new AtomicBoolean();
                new DesktopAccessFilter("secret").doFilter(ctx, next -> called.set(true));
                assertFalse(called.get());
                assertEquals(401, ctx.status());
            }
        }
    }
    @Test void validCredentialsAndStaticAssetsContinue() throws Throwable {
        for (String path : new String[]{"/api/health", "/", "/assets/index.js"}) {
            AtomicBoolean called = new AtomicBoolean();
            new DesktopAccessFilter("secret").doFilter(request(path, "secret"), next -> called.set(true));
            assertTrue(called.get());
        }
    }
    @Test void webAndIdeaStartupDoNotRequireDesktopCredential() throws Throwable {
        for (String token : new String[]{null, ""}) {
            AtomicBoolean called = new AtomicBoolean();
            new DesktopAccessFilter(token).doFilter(request("/api/health", null), next -> called.set(true));
            assertTrue(called.get());
        }
    }
}
