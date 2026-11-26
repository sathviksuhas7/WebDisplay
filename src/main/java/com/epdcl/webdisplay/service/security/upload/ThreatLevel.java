package com.epdcl.webdisplay.service.security.upload;

/**
 * How serious a blocked upload is. Ordered from least to most serious.
 *
 * INVALID    - not an attack: wrong format, too large, damaged, password protected.
 * SUSPICIOUS - hiding or tampering techniques with no proven payload
 *              (data hidden after the image end, mismatched request headers,
 *              unexpected archives, double extensions...).
 * MALICIOUS  - active content or a disguised program/script
 *              (shell script renamed to .pdf, PDF JavaScript, launch actions,
 *              executables, known malware signatures...).
 */
public enum ThreatLevel {
    INVALID,
    SUSPICIOUS,
    MALICIOUS;

    public boolean isSecurityIncident() {
        return this != INVALID;
    }
}
