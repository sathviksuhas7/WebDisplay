package com.epdcl.webdisplay.filter;

import com.epdcl.webdisplay.service.security.ratelimit.TokenBucketRateLimiter;

import jakarta.servlet.http.HttpServletRequest;

/** Gives tests access to the filter's package-private parts. */
public final class RateLimitFilterAccess {

    private RateLimitFilterAccess() { }

    public static String ruleName(String method, String path) {
        TokenBucketRateLimiter.Rule rule = RateLimitFilter.ruleFor(method, path);
        return rule == null ? null : rule.name();
    }

    public static Handle filter(boolean trustForwardedFor) {
        return new Handle(new RateLimitFilter(new TokenBucketRateLimiter(), true, trustForwardedFor));
    }

    public record Handle(RateLimitFilter filter) {
        public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res,
                             jakarta.servlet.FilterChain chain) throws Exception {
            filter.doFilter(req, res, chain);
        }

        public String clientIp(HttpServletRequest request) {
            return filter.clientIp(request);
        }
    }
}
