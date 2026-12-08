package com.epdcl.webdisplay.service.security.incident;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * In-memory counter for events that are too frequent to write to the audit log
 * one by one (rate-limit refusals). Keeps the last 15 minutes, at most 20,000
 * events, so memory stays small even during a flood.
 */
@Component
public class SecurityEventCounter {

    private static final long KEEP_MILLIS = 15 * 60_000L;
    private static final int MAX_EVENTS = 20_000;

    private record Event(long at, String type, String who) { }

    private final Deque<Event> events = new ArrayDeque<>();
    private final Clock clock;

    public SecurityEventCounter() {
        this(Clock.systemDefaultZone());
    }

    public SecurityEventCounter(Clock clock) {
        this.clock = clock;
    }

    public synchronized void record(String type, String who) {
        long now = clock.millis();
        trim(now);
        if (events.size() >= MAX_EVENTS) events.pollFirst();
        events.addLast(new Event(now, type, who == null ? "-" : who));
    }

    public synchronized int count(String type, long windowMillis) {
        long from = clock.millis() - windowMillis;
        int n = 0;
        for (Event e : events) if (e.at >= from && e.type.equals(type)) n++;
        return n;
    }

    /** The busiest sources ("ip:1.2.3.4", "user:7") for an event type in the window. */
    public synchronized Map<String, Long> top(String type, long windowMillis, int limit) {
        long from = clock.millis() - windowMillis;
        Map<String, Long> counts = new HashMap<>();
        for (Event e : events) if (e.at >= from && e.type.equals(type)) counts.merge(e.who, 1L, Long::sum);
        List<Map.Entry<String, Long>> sorted = counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(limit).collect(Collectors.toList());
        Map<String, Long> out = new LinkedHashMap<>();
        sorted.forEach(en -> out.put(en.getKey(), en.getValue()));
        return out;
    }

    private void trim(long now) {
        while (!events.isEmpty() && events.peekFirst().at < now - KEEP_MILLIS) events.pollFirst();
    }
}
