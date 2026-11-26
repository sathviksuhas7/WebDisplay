package com.epdcl.webdisplay.service.security.upload;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Everything learned about one uploaded file. Built for every upload,
 * whether it is accepted or rejected.
 */
public final class UploadInspectionReport {

    /** A file found inside the upload (for example a PDF attachment). */
    public record EmbeddedFile(String name, byte[] bytes, String actualType) { }

    private final String originalFilename;
    private final String declaredContentType;
    private final long size;
    private final String sha256;
    private final LocalDateTime inspectedAt = LocalDateTime.now();

    private String claimedType = "unknown";
    private String actualType = "unknown";
    private String antivirusResult = "not scanned";
    private final List<UploadFinding> findings = new ArrayList<>();
    private final List<EmbeddedFile> embeddedFiles = new ArrayList<>();
    private final Set<String> codes = new LinkedHashSet<>();

    public UploadInspectionReport(String originalFilename, String declaredContentType, long size, String sha256) {
        this.originalFilename = originalFilename;
        this.declaredContentType = declaredContentType;
        this.size = size;
        this.sha256 = sha256;
    }

    /** Adds a finding; the same code is only recorded once (first evidence wins). */
    public void add(UploadFinding finding) {
        if (finding != null && codes.add(finding.code())) {
            findings.add(finding);
        }
    }

    public boolean has(String code) {
        return codes.contains(code);
    }

    public void addEmbeddedFile(EmbeddedFile file) {
        embeddedFiles.add(file);
    }

    public boolean isBlocked() {
        return findings.stream().anyMatch(UploadFinding::blocking);
    }

    /** Most serious level among the blocking findings. */
    public ThreatLevel verdict() {
        return findings.stream().filter(UploadFinding::blocking)
                .map(UploadFinding::level)
                .max(Comparator.naturalOrder())
                .orElse(ThreatLevel.INVALID);
    }

    public List<UploadFinding> blockingFindings() {
        return findings.stream().filter(UploadFinding::blocking)
                .sorted(Comparator.comparing(UploadFinding::level).reversed())
                .toList();
    }

    public List<UploadFinding> notes() {
        return findings.stream().filter(f -> !f.blocking()).toList();
    }

    /** First message that is safe to show to the uploader, if any. */
    public Optional<String> userMessage() {
        return blockingFindings().stream().map(UploadFinding::userMessage)
                .filter(m -> m != null && !m.isBlank()).findFirst();
    }

    public List<UploadFinding> findings() { return Collections.unmodifiableList(findings); }
    public List<EmbeddedFile> embeddedFiles() { return Collections.unmodifiableList(embeddedFiles); }
    public String originalFilename() { return originalFilename; }
    public String declaredContentType() { return declaredContentType; }
    public long size() { return size; }
    public String sha256() { return sha256; }
    public LocalDateTime inspectedAt() { return inspectedAt; }
    public String claimedType() { return claimedType; }
    public String actualType() { return actualType; }
    public String antivirusResult() { return antivirusResult; }

    public void setClaimedType(String claimedType) { this.claimedType = claimedType; }
    public void setActualType(String actualType) { this.actualType = actualType; }
    public void setAntivirusResult(String antivirusResult) { this.antivirusResult = antivirusResult; }
}
