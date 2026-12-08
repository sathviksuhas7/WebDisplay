package com.epdcl.webdisplay.service.scheduler;

import java.util.function.BooleanSupplier;

/**
 * Given to a running job. Before every protected action (sending a message,
 * changing data) a job calls {@link #ensureOwner()}: it throws if this server
 * no longer owns the run (another server took it over after missed heartbeats,
 * e.g. because this server was frozen). It checks the database, so it is
 * correct even right after the process resumes.
 */
public final class JobContext {

    private final long runId;
    private final BooleanSupplier ownerInDatabase;
    private volatile boolean lost;

    JobContext(long runId, BooleanSupplier ownerInDatabase) {
        this.runId = runId;
        this.ownerInDatabase = ownerInDatabase;
    }

    public long runId() {
        return runId;
    }

    /** Throws LostOwnershipException if this run is no longer ours. */
    public void ensureOwner() {
        if (lost || Thread.currentThread().isInterrupted() || !ownerInDatabase.getAsBoolean()) {
            lost = true;
            throw new LostOwnershipException(runId);
        }
    }

    public boolean isLost() {
        return lost;
    }

    void markLost() {
        lost = true;
    }

    /** This server no longer owns the run; the job must stop without doing anything more. */
    public static final class LostOwnershipException extends IllegalStateException {
        LostOwnershipException(long runId) {
            super("Run #" + runId + " is no longer owned by this server (it was taken over); stopping.");
        }
    }
}
