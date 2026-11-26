package com.epdcl.webdisplay.service.security.upload;

/**
 * Where upload security outcomes are recorded. The Spring implementation
 * writes the audit log, application log and quarantine; tests use a simple
 * in-memory implementation.
 */
public interface UploadIncidentSink {

    /** Called before inspection. Throws UploadRejectedException if this uploader is temporarily locked out. */
    void checkAllowed(String purpose);

    /**
     * Records a refused upload (report + original bytes for quarantine).
     *
     * @return true only if the incident was durably stored (incident report
     *         and/or audit row). false means it exists only in the application
     *         log, and the uploader must not be told it was recorded.
     */
    boolean recordRejection(String reference, UploadInspectionReport report, byte[] original, String purpose);

    /** Records an accepted upload (application log only). */
    void recordAccepted(UploadInspectionReport report, String purpose);
}
