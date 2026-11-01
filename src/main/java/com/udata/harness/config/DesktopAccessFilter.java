package com.udata.harness.config;

import org.noear.solon.annotation.Component;
import org.noear.solon.core.handle.Context;
import org.noear.solon.core.handle.Filter;
import org.noear.solon.core.handle.FilterChain;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Desktop-only process credential. Web/IDEA startup remains unchanged. */
@Component(index = -2000)
public class DesktopAccessFilter implements Filter {
    private final String token;

    public DesktopAccessFilter() { this(System.getenv("UDATA_DESKTOP_TOKEN")); }
    DesktopAccessFilter(String token) { this.token = token; }

    @Override
    public void doFilter(Context ctx, FilterChain chain) throws Throwable {
        if (token != null && !token.isEmpty() && ("/api".equals(ctx.path()) || ctx.path().startsWith("/api/"))) {
            String provided = ctx.header("X-Desktop-Token");
            if (provided == null || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8))) {
                ctx.status(401);
                ctx.headerSet("Cache-Control", "no-store");
                ctx.output("Desktop authorization required");
                return;
            }
        }
        chain.doFilter(ctx);
    }
}
