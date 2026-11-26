package com.epdcl.webdisplay.service.security.upload;

/**
 * One thing the inspector found in an uploaded file.
 *
 * @param code        stable machine code, e.g. PDF_JAVASCRIPT (used in audit/ELK)
 * @param level       how serious it is
 * @param blocking    true = the upload must be rejected; false = noted only
 *                    (for example a normal web link inside a PDF, which is
 *                    removed when the clean copy is saved)
 * @param title       short human description, e.g. "JavaScript inside PDF"
 * @param detail      what exactly was found and where
 * @param evidence    printable excerpt of the offending bytes (never executed)
 * @param userMessage safe text that may be shown to the uploader (INVALID only)
 */
public record UploadFinding(
        String code,
        ThreatLevel level,
        boolean blocking,
        String title,
        String detail,
        String evidence,
        String userMessage) {

    public static UploadFinding block(ThreatLevel level, String code, String title,
                                      String detail, String evidence) {
        return new UploadFinding(code, level, true, title, detail, evidence, null);
    }

    public static UploadFinding invalid(String code, String title, String detail,
                                        String userMessage) {
        return new UploadFinding(code, ThreatLevel.INVALID, true, title, detail, null, userMessage);
    }

    public static UploadFinding note(String code, String title, String detail, String evidence) {
        return new UploadFinding(code, ThreatLevel.INVALID, false, title, detail, evidence, null);
    }
}
