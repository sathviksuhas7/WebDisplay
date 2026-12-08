package com.epdcl.webdisplay.filter;

import com.epdcl.webdisplay.service.security.incident.AccessControlService;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Refuses every request from an IP address an admin has blocked, before rate
 * limiting, sign-in or any other work. Uses an in-memory list (no database work
 * per request). The client IP is worked out exactly like RateLimitFilter does.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 40)
public class IpBlockFilter extends OncePerRequestFilter {

    private final AccessControlService access;
    private final boolean trustForwardedFor;

    public IpBlockFilter(AccessControlService access,
                         @Value("${app.ratelimit.trust-forwarded-for:false}") boolean trustForwardedFor) {
        this.access = access;
        this.trustForwardedFor = trustForwardedFor;
    }

    public static String clientIp(HttpServletRequest request, boolean trustForwardedFor) {
        if (trustForwardedFor) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String first = forwarded.split(",")[0].trim();
                if (!first.isEmpty() && first.length() <= 45) {
                    return first;
                }
            }
        }
        return request.getRemoteAddr();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String ip = clientIp(request, trustForwardedFor);
        if (!access.isIpBlocked(ip == null ? null : ip.toLowerCase())) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setHeader("Cache-Control", "no-store");
        response.setCharacterEncoding("UTF-8");
        String message = "Access from your network is temporarily blocked for security reasons. "
                + "If you are a customer, please contact the bank.";
        if (request.getServletPath().startsWith("/api/")) {
            response.setContentType("application/json");
            response.getWriter().write("{\"message\":\"" + message + "\",\"errorCode\":\"IP_BLOCKED\"}");
        } else {
            response.setContentType("text/html");
            response.getWriter().write("<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><title>Access blocked</title></head>"
                    + "<body style=\"font-family:sans-serif;max-width:560px;margin:60px auto\"><h2>Access blocked</h2><p>"
                    + message + "</p></body></html>");
        }
    }
}
