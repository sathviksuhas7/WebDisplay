package com.epdcl.webdisplay.testsupport;

import com.epdcl.webdisplay.service.scheduler.SchedulerTestHook;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * TEST ONLY (src/test): runs inside the claim transaction, between claiming a job
 * and writing its history row. Can fail once on demand (simulated crash), or
 * sleep so a real process can be killed with kill -9 at exactly that point.
 * Registered only with app.scheduler.test-hook=true.
 */
@Component
@ConditionalOnProperty(name = "app.scheduler.test-hook", havingValue = "true")
public class CrashingClaimHook implements SchedulerTestHook {

    public static volatile boolean failNext;

    @Value("${app.scheduler.test-hook-sleep-ms:0}")
    private long sleepMs;

    @Override
    public void afterClaim(Long jobId) {
        if (failNext) {
            failNext = false;
            throw new IllegalStateException("Simulated crash between claiming job #" + jobId + " and writing its history");
        }
        if (sleepMs > 0) {
            org.slf4j.LoggerFactory.getLogger("TEST_HOOK").warn("CLAIMED job #{} - pausing {} ms before writing history", jobId, sleepMs);
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
