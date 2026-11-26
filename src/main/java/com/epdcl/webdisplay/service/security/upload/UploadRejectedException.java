package com.epdcl.webdisplay.service.security.upload;

/**
 * Thrown when an upload is refused. Extends IllegalArgumentException so the
 * existing error handling answers HTTP 400 with the message.
 *
 * The message is safe for the uploader: for attacks it does not reveal which
 * check fired (that would teach an attacker how to get around it). The full
 * details are in the audit log, the application log and the incident report,
 * found by the reference number.
 */
public class UploadRejectedException extends IllegalArgumentException {

    private final String reference;
    private final transient UploadInspectionReport report;

    public UploadRejectedException(String message, String reference, UploadInspectionReport report) {
        super(message);
        this.reference = reference;
        this.report = report;
    }

    public String reference() { return reference; }

    public UploadInspectionReport report() { return report; }
}
