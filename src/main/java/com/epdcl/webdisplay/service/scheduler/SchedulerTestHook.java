package com.epdcl.webdisplay.service.scheduler;

/**
 * Test seam only: called inside the claim transaction, between claiming a job
 * and writing its history row. The application has no implementation; tests use
 * one to simulate a crash at exactly that point.
 */
@FunctionalInterface
public interface SchedulerTestHook {
    void afterClaim(Long jobId);
}
