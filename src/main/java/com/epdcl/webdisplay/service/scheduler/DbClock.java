package com.epdcl.webdisplay.service.scheduler;

import java.time.LocalDateTime;

/**
 * The scheduler's clock: the DATABASE's current time (in this server's time
 * zone), so all servers agree on "now" even if their own clocks differ.
 */
@FunctionalInterface
public interface DbClock {
    LocalDateTime now();
}
