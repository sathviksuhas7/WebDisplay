package com.epdcl.webdisplay.filter;

import com.epdcl.webdisplay.service.security.ratelimit.ClientRateLimiter;

import jakarta.servlet.http.HttpServletRequest;

import java.util.List;

/** Gives tests access to the filter's package-private parts. */
public final class RateLimitFilterAccess {

    private RateLimitFilterAccess() { }

    public static String ruleName(String method, String path) {
        return RateLimitFilter.ruleName(method, path);
    }

    public static ClientRateLimiter.Rule parse(String name, String text) {
        return RateLimitFilter.parse(name, text);
    }

    public static Handle filter(boolean trustForwardedFor) {
        return new Handle(new RateLimitFilter(new ClientRateLimiter(), true, trustForwardedFor));
    }

    public record Handle(RateLimitFilter filter) {
        public void doFilter(jakarta.servlet.ServletRequest req, jakarta.servlet.ServletResponse res,
                             jakarta.servlet.FilterChain chain) throws Exception {
            filter.doFilter(req, res, chain);
        }

        public String clientIp(HttpServletRequest request) {
            return filter.clientIp(request);
        }

        public List<ClientRateLimiter.Rule> rules() {
            return filter.rules();
        }

        /** Incident response: counter + Emergency Mode. */
        public Handle withIncidentResponse(com.epdcl.webdisplay.service.security.incident.SecurityEventCounter counter,
                                           com.epdcl.webdisplay.service.security.incident.EmergencyModeService emergency) {
            filter.setIncidentResponse(counter, emergency);
            return this;
        }
    }
}
