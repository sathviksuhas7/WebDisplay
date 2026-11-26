package com.epdcl.webdisplay.service.security.upload;

import java.util.List;
import java.util.Map;

/** Small dependency-free JSON writer for incident reports. */
final class IncidentJson {

    private IncidentJson() { }

    static String build(String reference, UploadInspectionReport r, String purpose, Map<String, Object> who,
                        String quarantine) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        field(sb, "reference", reference).append(",\n");
        field(sb, "time", r.inspectedAt().toString()).append(",\n");
        field(sb, "verdict", r.isBlocked() ? r.verdict().name() : "ACCEPTED").append(",\n");
        field(sb, "purpose", purpose).append(",\n");
        for (Map.Entry<String, Object> e : who.entrySet()) {
            field(sb, e.getKey(), e.getValue() == null ? null : String.valueOf(e.getValue())).append(",\n");
        }
        field(sb, "fileName", r.originalFilename()).append(",\n");
        field(sb, "declaredContentType", r.declaredContentType()).append(",\n");
        sb.append("  \"sizeBytes\": ").append(r.size()).append(",\n");
        field(sb, "sha256", r.sha256()).append(",\n");
        field(sb, "claimedType", r.claimedType()).append(",\n");
        field(sb, "actualType", r.actualType()).append(",\n");
        field(sb, "antivirus", r.antivirusResult()).append(",\n");
        field(sb, "quarantine", quarantine).append(",\n");
        sb.append("  \"embeddedFiles\": [");
        List<UploadInspectionReport.EmbeddedFile> files = r.embeddedFiles();
        for (int i = 0; i < files.size(); i++) {
            UploadInspectionReport.EmbeddedFile f = files.get(i);
            sb.append(i == 0 ? "\n" : ",\n").append("    {\"name\": ").append(q(f.name()))
                    .append(", \"sizeBytes\": ").append(f.bytes().length)
                    .append(", \"actualType\": ").append(q(f.actualType())).append("}");
        }
        sb.append(files.isEmpty() ? "],\n" : "\n  ],\n");
        sb.append("  \"findings\": [");
        List<UploadFinding> findings = r.findings();
        for (int i = 0; i < findings.size(); i++) {
            UploadFinding f = findings.get(i);
            sb.append(i == 0 ? "\n" : ",\n")
                    .append("    {\"code\": ").append(q(f.code()))
                    .append(", \"level\": ").append(q(f.level().name()))
                    .append(", \"blocking\": ").append(f.blocking())
                    .append(", \"title\": ").append(q(f.title()))
                    .append(", \"detail\": ").append(q(f.detail()))
                    .append(", \"evidence\": ").append(q(f.evidence())).append("}");
        }
        sb.append(findings.isEmpty() ? "]\n" : "\n  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static StringBuilder field(StringBuilder sb, String name, String value) {
        return sb.append("  ").append(q(name)).append(": ").append(q(value));
    }

    static String q(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '<' -> sb.append("\\u003c"); // keeps the JSON inert if ever shown in a page
                case '>' -> sb.append("\\u003e");
                case '&' -> sb.append("\\u0026");
                default -> {
                    if (c < 0x20 || (c >= 0x7F && c <= 0x9F) || c == ' ' || c == ' '
                            || (c >= '‪' && c <= '‮') || (c >= '⁦' && c <= '⁩')) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
