package com.epdcl.webdisplay.service.scheduler;

import java.util.List;
import java.util.Map;

/**
 * Something an admin can schedule. Developers add a new kind of job by adding a
 * Spring bean that implements this; admins then choose it in the Job Scheduler
 * tab and set when it runs. Nothing an admin types is ever run as code.
 */
public interface JobType {

    /** Stable key stored in the database, e.g. "SEND_MESSAGE". */
    String key();

    /** Name shown to admins. */
    String label();

    /** One line explaining what the job does. */
    String description();

    /** The details an admin fills in (may be empty). */
    List<Param> params();

    /**
     * Checks the details before the job is saved. Throw IllegalArgumentException
     * with a clear message if something is wrong. Required/length checks are done
     * already; override for extra checks (e.g. "this user exists").
     */
    default void validate(Map<String, String> params) {
    }

    /**
     * Does the work and returns a short summary for the run history.
     * Throwing marks the run FAILED with the exception's message.
     * Call {@code ctx.ensureOwner()} before every protected action (sending,
     * changing data); it stops the job if another server has taken the run over.
     */
    String run(Map<String, String> params, JobContext ctx) throws Exception;

    /** A detail an admin fills in. type is "text", "textarea" or "number". */
    record Param(String name, String label, String type, boolean required, int maxLength, String hint) {
    }
}
