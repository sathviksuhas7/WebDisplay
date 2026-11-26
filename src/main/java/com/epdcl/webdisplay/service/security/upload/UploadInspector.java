package com.epdcl.webdisplay.service.security.upload;

import com.epdcl.webdisplay.service.security.upload.UploadInspectionReport.EmbeddedFile;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSBoolean;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSDocument;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSObjectKey;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Deep inspection of uploaded identity / address documents.
 *
 * Every file goes through every check, accepted or not, and every problem is
 * recorded with evidence (what was found and where). Nothing here executes,
 * renders or "cleans" the upload: it only reads bytes.
 *
 * Accepted formats: PDF, JPEG, PNG. Everything else is rejected, and if the
 * real content is a program or script disguised with an innocent name the
 * finding says exactly what it really is.
 *
 * Pure Java + PDFBox, no Spring, so it can be unit-tested directly.
 */
public class UploadInspector {

    // ------------------------------------------------------------------ limits
    public static final int MAX_BYTES = 5 * 1024 * 1024;
    public static final int MAX_PDF_PAGES = 20;
    public static final long MAX_IMAGE_PIXELS = 25_000_000L;
    private static final int MAX_FILENAME_LENGTH = 200;
    private static final int MAX_PDF_OBJECTS = 200_000;
    private static final int MAX_DECODED_STREAM_BYTES = 20 * 1024 * 1024;
    private static final long MAX_DECODED_TOTAL_BYTES = 100L * 1024 * 1024;
    /** Pixel data of images is decoded only to verify it is complete (counted, not kept). */
    private static final long MAX_PIXEL_BYTES_PER_PIXEL = 16;          // up to 8 colour channels x 16 bits
    private static final long MAX_DECODED_PIXEL_TOTAL_BYTES = 2_000_000_000L;
    /** Total attachment bytes kept for antivirus scanning (each attachment is kept whole, never truncated). */
    private static final long MAX_EMBEDDED_TOTAL_BYTES = 25L * 1024 * 1024;
    private static final int MAX_TEXT_CHUNK_INFLATED = 1024 * 1024;
    private static final int MAX_EVIDENCE = 160;

    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("pdf", "jpg", "jpeg", "png");

    /** Extensions that mean "this runs code" if they appear anywhere in a name. */
    private static final Set<String> DANGEROUS_EXTENSIONS = Set.of(
            "sh", "bash", "zsh", "ksh", "csh", "command", "run", "bin", "elf", "so", "dylib", "app",
            "exe", "com", "bat", "cmd", "ps1", "psm1", "vbs", "vbe", "js", "jse", "wsf", "wsh", "hta",
            "scr", "pif", "msi", "msp", "dll", "cpl", "jar", "war", "ear", "class", "jsp", "jspx", "jspf",
            "php", "php3", "php4", "php5", "phtml", "phar", "asp", "aspx", "ashx", "cer", "py", "pyc",
            "pl", "cgi", "rb", "lua", "html", "htm", "xhtml", "shtml", "svg", "xml", "xsl", "swf",
            "lnk", "url", "reg", "inf", "apk", "dmg", "pkg", "deb", "rpm", "iso", "img", "vhd",
            "docm", "xlsm", "pptm", "zip", "rar", "7z", "gz", "tgz", "tar", "bz2", "xz");

    private static final Set<String> WINDOWS_RESERVED = Set.of(
            "con", "prn", "aux", "nul", "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8",
            "com9", "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9");

    /** PDF names that mean active content; used to spot hex-obfuscated names like /J#61vaScript. */
    private static final Set<String> DANGEROUS_PDF_NAMES = Set.of(
            "JavaScript", "JS", "Launch", "EmbeddedFile", "EmbeddedFiles", "OpenAction", "AA", "URI",
            "SubmitForm", "ImportData", "GoToR", "GoToE", "RichMedia", "XFA", "AcroForm", "Rendition");

    // --------------------------------------------------------- code patterns
    private enum Family {
        SHELL("Unix shell commands"),
        WINDOWS("Windows command / PowerShell"),
        SERVER_CODE("Server-side code / web shell"),
        BROWSER("HTML / browser script"),
        INJECTION("Injection payload");

        final String label;
        Family(String label) { this.label = label; }
    }

    private record CodePattern(String text, Family family, String meaning, ThreatLevel level) { }

    /** Looked for (case-insensitive) in every non-pixel part of every upload. */
    private static final List<CodePattern> CODE_PATTERNS = List.of(
            p("#!/bin/", Family.SHELL, "script interpreter line (shebang)"),
            p("#!/usr/bin/", Family.SHELL, "script interpreter line (shebang)"),
            p("#! /bin/", Family.SHELL, "script interpreter line (shebang)"),
            p("/bin/bash", Family.SHELL, "runs bash"),
            p("/bin/sh ", Family.SHELL, "runs sh"),
            p("/bin/sh\n", Family.SHELL, "runs sh"),
            p("bash -i", Family.SHELL, "interactive shell (reverse shell)"),
            p("/dev/tcp/", Family.SHELL, "network socket from shell (reverse shell)"),
            p("/dev/udp/", Family.SHELL, "network socket from shell"),
            p("nc -e ", Family.SHELL, "netcat command execution (reverse shell)"),
            p("ncat -e", Family.SHELL, "ncat command execution (reverse shell)"),
            p("mkfifo ", Family.SHELL, "named pipe (reverse shell technique)"),
            p("chmod +x", Family.SHELL, "makes a file executable"),
            p("chmod 777", Family.SHELL, "changes file permissions"),
            p("wget http", Family.SHELL, "downloads a remote file"),
            p("curl http", Family.SHELL, "downloads a remote file"),
            p("curl -s http", Family.SHELL, "downloads a remote file"),
            p("rm -rf /", Family.SHELL, "deletes files"),
            p("/etc/passwd", Family.SHELL, "reads system accounts file"),
            p("/etc/shadow", Family.SHELL, "reads system password hashes"),
            p("crontab ", Family.SHELL, "schedules a command (persistence)"),
            p("base64 -d", Family.SHELL, "decodes a hidden payload"),
            p("base64 --decode", Family.SHELL, "decodes a hidden payload"),
            p("python -c", Family.SHELL, "runs inline Python"),
            p("python3 -c", Family.SHELL, "runs inline Python"),
            p("perl -e ", Family.SHELL, "runs inline Perl"),
            p("sh -c ", Family.SHELL, "runs a shell command"),
            p("whoami", Family.SHELL, "checks which user it runs as (reconnaissance)"),
            p("uname -a", Family.SHELL, "collects system information (reconnaissance)"),
            p("powershell", Family.WINDOWS, "PowerShell"),
            p("cmd.exe", Family.WINDOWS, "Windows command prompt"),
            p("cmd /c", Family.WINDOWS, "Windows command execution"),
            p("wscript.shell", Family.WINDOWS, "Windows script host command execution"),
            p("-encodedcommand", Family.WINDOWS, "hidden PowerShell command"),
            p("invoke-expression", Family.WINDOWS, "PowerShell code execution"),
            p("downloadstring(", Family.WINDOWS, "PowerShell download"),
            p("rundll32", Family.WINDOWS, "runs a DLL"),
            p("regsvr32", Family.WINDOWS, "registers/runs a DLL"),
            p("mshta ", Family.WINDOWS, "runs an HTML application"),
            p("certutil -", Family.WINDOWS, "certutil download/decode trick"),
            p("bitsadmin", Family.WINDOWS, "background download"),
            p("<?php", Family.SERVER_CODE, "PHP code"),
            p("<%@ page", Family.SERVER_CODE, "JSP page directive"),
            p("<%@page", Family.SERVER_CODE, "JSP page directive"),
            p("<jsp:", Family.SERVER_CODE, "JSP tag"),
            p("runtime.getruntime", Family.SERVER_CODE, "Java command execution"),
            p("processbuilder", Family.SERVER_CODE, "Java command execution"),
            p("java.lang.runtime", Family.SERVER_CODE, "Java command execution"),
            p("javax.script", Family.SERVER_CODE, "Java script engine"),
            p("shell_exec(", Family.SERVER_CODE, "PHP command execution"),
            p("passthru(", Family.SERVER_CODE, "PHP command execution"),
            p("system($_", Family.SERVER_CODE, "PHP command execution from request"),
            p("eval($_", Family.SERVER_CODE, "PHP code execution from request"),
            p("base64_decode(", Family.SERVER_CODE, "decodes a hidden payload"),
            p("eval(", Family.SERVER_CODE, "dynamic code execution"),
            p("exec(", Family.SERVER_CODE, "command/code execution"),
            p("t(java.lang", Family.SERVER_CODE, "Spring expression injection"),
            p("${jndi:", Family.INJECTION, "Log4Shell JNDI lookup"),
            p("${env:", Family.INJECTION, "log/template lookup injection"),
            p("<!entity", Family.INJECTION, "XML external entity (XXE)"),
            p("system \"file:", Family.INJECTION, "XML external entity reading local files"),
            p("union select", Family.INJECTION, "SQL injection"),
            p("drop table", Family.INJECTION, "SQL injection"),
            p("' or '1'='1", Family.INJECTION, "SQL injection"),
            p("<script", Family.BROWSER, "HTML script tag"),
            p("javascript:", Family.BROWSER, "javascript: link"),
            p("vbscript:", Family.BROWSER, "vbscript: link"),
            p("onerror=", Family.BROWSER, "HTML event handler"),
            p("onload=", Family.BROWSER, "HTML event handler"),
            p("<iframe", Family.BROWSER, "hidden frame"),
            p("document.cookie", Family.BROWSER, "steals cookies"),
            p("<html", Family.BROWSER, "HTML page"),
            p("data:text/html", Family.BROWSER, "embedded HTML page"));

    private static CodePattern p(String text, Family family, String meaning) {
        return new CodePattern(text, family, meaning, ThreatLevel.MALICIOUS);
    }

    private static final Pattern PDF_HEX_NAME = Pattern.compile("/([A-Za-z0-9#]*#[0-9A-Fa-f]{2}[A-Za-z0-9#]*)");

    // =====================================================================

    /**
     * Inspects one upload.
     *
     * @param bytes               the uploaded bytes (never modified)
     * @param originalFilename    name sent by the browser, or null (Base64 uploads)
     * @param declaredContentType Content-Type sent by the browser, or null
     */
    public UploadInspectionReport inspect(byte[] bytes, String originalFilename, String declaredContentType) {
        byte[] data = bytes == null ? new byte[0] : bytes;
        UploadInspectionReport report = new UploadInspectionReport(
                originalFilename, declaredContentType, data.length, sha256(data));

        String extension = checkFilename(originalFilename, report);

        if (data.length == 0) {
            report.add(UploadFinding.invalid("EMPTY_FILE", "Empty file", "The upload contained 0 bytes.",
                    "The selected file is empty. Please choose the document again."));
            return report;
        }
        if (data.length > MAX_BYTES) {
            report.add(UploadFinding.invalid("FILE_TOO_LARGE", "File too large",
                    "Size " + data.length + " bytes is over the " + MAX_BYTES + " byte limit.",
                    "The file is larger than 5 MB. Please upload a smaller scan or photo."));
            // Still identify what it is, so a disguised program is reported as such.
        }

        FileKind actual = identify(data);
        report.setActualType(actual.label);
        report.setClaimedType(extension == null ? "not stated" : extension.toUpperCase(Locale.ROOT));

        checkDisguise(data, extension, actual, report);
        checkDeclaredContentType(declaredContentType, actual, report);

        // Signatures that must never appear anywhere in a document.
        scanForEmbeddedPrograms(data, 0, data.length, "file", report);
        scanForArchivePolyglot(data, report);

        if (data.length <= MAX_BYTES) {
            switch (actual) {
                case PDF -> inspectPdf(data, report);
                case JPEG -> inspectJpeg(data, report);
                case PNG -> inspectPng(data, report);
                default -> scanCode(data, 0, data.length, "file content", report); // already blocked; record payload
            }
        }
        return report;
    }

    // ================================================================ filename

    private String checkFilename(String name, UploadInspectionReport report) {
        if (name == null) {
            return null; // Base64 upload: type comes from content only.
        }
        if (name.isBlank()) {
            report.add(UploadFinding.invalid("FILENAME_MISSING", "No file name", "The upload had an empty file name.",
                    "The file has no name. Please choose the document again."));
            return null;
        }
        if (name.length() > MAX_FILENAME_LENGTH) {
            report.add(UploadFinding.invalid("FILENAME_TOO_LONG", "File name too long",
                    "File name is " + name.length() + " characters.", "The file name is too long. Please rename it and try again."));
        }
        if (name.contains("/") || name.contains("\\") || name.contains("..") || name.startsWith("~")) {
            report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "FILENAME_PATH_TRAVERSAL",
                    "Path traversal in file name",
                    "The file name contains folder navigation, an attempt to write outside the upload folder.",
                    excerpt(name)));
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "FILENAME_CONTROL_CHARACTERS",
                        "Hidden control characters in file name",
                        "Character U+" + String.format("%04X", (int) c) + " at position " + i
                                + " (used to cut off or hide part of a name, e.g. a NUL byte before .pdf).",
                        excerpt(name)));
                break;
            }
            if (c == '‮' || c == '‭' || c == '‪' || c == '‫' || c == '‬'
                    || (c >= '⁦' && c <= '⁩') || c == '‎' || c == '‏'
                    || (c >= '​' && c <= '‍') || c == '﻿') {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "FILENAME_UNICODE_SPOOFING",
                        "Invisible text-direction characters in file name",
                        "Character U+" + String.format("%04X", (int) c) + " at position " + i
                                + " makes the name display differently from its real extension "
                                + "(e.g. 'photo_‮gpj.sh' looks like 'photo_hs.jpg').",
                        excerpt(name)));
                break;
            }
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (CodePattern cp : CODE_PATTERNS) {
            if (cp.family == Family.INJECTION || cp.family == Family.BROWSER) {
                if (lower.contains(cp.text)) {
                    report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "FILENAME_INJECTION",
                            "Attack code in file name",
                            "The file name contains " + cp.meaning + " (" + cp.family.label
                                    + "), aimed at whoever views or logs the name.",
                            excerpt(name)));
                    break;
                }
            }
        }
        if (name.endsWith(".") || name.endsWith(" ")) {
            report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "FILENAME_TRAILING_DOT_OR_SPACE",
                    "File name ends with a dot or space",
                    "Windows silently drops trailing dots/spaces, changing the real extension.", excerpt(name)));
        }

        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1).trim();
        while (base.endsWith(".")) base = base.substring(0, base.length() - 1);
        String[] parts = base.split("\\.");
        String extension = parts.length > 1 ? parts[parts.length - 1].toLowerCase(Locale.ROOT) : null;

        if (parts.length > 0 && WINDOWS_RESERVED.contains(parts[0].toLowerCase(Locale.ROOT))) {
            report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "FILENAME_RESERVED_DEVICE_NAME",
                    "Reserved device name", "'" + parts[0] + "' is a Windows device name.", excerpt(name)));
        }
        for (int i = 1; i < parts.length - 1; i++) {
            String inner = parts[i].toLowerCase(Locale.ROOT).trim();
            if (DANGEROUS_EXTENSIONS.contains(inner)) {
                report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "FILENAME_DOUBLE_EXTENSION",
                        "Hidden program extension in file name",
                        "The name contains '." + inner + "' before the final extension (e.g. 'id.php.jpg'), "
                                + "a trick to get a script past extension checks or misconfigured servers.",
                        excerpt(name)));
                break;
            }
        }
        if (extension == null) {
            report.add(UploadFinding.invalid("EXTENSION_MISSING", "No file extension",
                    "The file name has no extension.", "Only PDF, JPG, JPEG and PNG files are allowed."));
        } else if (!ALLOWED_EXTENSIONS.contains(extension)) {
            if (DANGEROUS_EXTENSIONS.contains(extension)) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "EXTENSION_EXECUTABLE",
                        "Program or script file", "The file extension is '." + extension + "'.", excerpt(name)));
            } else {
                report.add(UploadFinding.invalid("EXTENSION_NOT_ALLOWED", "File type not allowed",
                        "The file extension is '." + extension + "'.",
                        "Only PDF, JPG, JPEG and PNG files are allowed."
                                + ("heic".equals(extension) || "heif".equals(extension)
                                ? " iPhone HEIC photos must be exported as JPG first." : "")));
            }
        }
        return extension;
    }

    // ========================================================= identification

    /** What a file really is, by its bytes. */
    enum FileKind {
        PDF("PDF document", false), JPEG("JPEG image", false), PNG("PNG image", false),
        GIF("GIF image", false), BMP("BMP image", false), TIFF("TIFF image", false), WEBP("WebP image", false),
        HEIC("HEIC/HEIF photo", false), VIDEO("Video / MP4 container", false),
        ELF("Linux executable (ELF)", true), PE("Windows executable (EXE/DLL)", true),
        MZ("DOS/Windows executable (MZ)", true), MACHO("macOS executable (Mach-O)", true),
        JAVA_CLASS("Java class file", true), SHELL_SCRIPT("Shell script (#!)", true),
        BATCH("Windows batch script", true), POWERSHELL("PowerShell script", true),
        PHP("PHP script", true), JSP("JSP page / web shell", true), HTML("HTML page", true),
        SVG("SVG image with script capability", true), XML("XML document", false),
        ZIP("ZIP archive (or JAR/APK/Office)", false), RAR("RAR archive", false), SEVEN_ZIP("7-Zip archive", false),
        GZIP("GZIP archive", false), OLE("Microsoft Office (legacy) document", false), RTF("RTF document", false),
        POSTSCRIPT("PostScript program", true), TEXT("Plain text", false), UNKNOWN("Unknown binary data", false);

        final String label;
        final boolean executable;
        FileKind(String label, boolean executable) { this.label = label; this.executable = executable; }
    }

    static FileKind identify(byte[] b) {
        if (startsWith(b, 0, "%PDF-")) return FileKind.PDF;
        if (b.length >= 3 && u(b, 0) == 0xFF && u(b, 1) == 0xD8 && u(b, 2) == 0xFF) return FileKind.JPEG;
        if (b.length >= 8 && u(b, 0) == 0x89 && startsWith(b, 1, "PNG") && u(b, 4) == 0x0D && u(b, 5) == 0x0A
                && u(b, 6) == 0x1A && u(b, 7) == 0x0A) return FileKind.PNG;
        if (b.length >= 4 && u(b, 0) == 0x7F && startsWith(b, 1, "ELF")) return FileKind.ELF;
        if (startsWith(b, 0, "MZ")) return peHeaderAt(b, 0) ? FileKind.PE : FileKind.MZ;
        if (b.length >= 4) {
            int m = ((u(b, 0) << 24) | (u(b, 1) << 16) | (u(b, 2) << 8) | u(b, 3));
            if (m == 0xFEEDFACE || m == 0xFEEDFACF || m == 0xCEFAEDFE || m == 0xCFFAEDFE) return FileKind.MACHO;
            if (m == 0xCAFEBABE && b.length >= 8) {
                int major = (u(b, 6) << 8) | u(b, 7);
                return major >= 45 && major <= 80 ? FileKind.JAVA_CLASS : FileKind.MACHO; // fat Mach-O otherwise
            }
        }
        if (startsWith(b, 0, "GIF87a") || startsWith(b, 0, "GIF89a")) return FileKind.GIF;
        if (startsWith(b, 0, "II*\0") || startsWith(b, 0, "MM\0*")) return FileKind.TIFF;
        if (startsWith(b, 0, "RIFF") && startsWith(b, 8, "WEBP")) return FileKind.WEBP;
        if (startsWith(b, 4, "ftyp")) {
            String brand = new String(b, 8, Math.min(4, Math.max(0, b.length - 8)), StandardCharsets.ISO_8859_1);
            return brand.startsWith("hei") || brand.startsWith("mif1") || brand.startsWith("hev")
                    ? FileKind.HEIC : FileKind.VIDEO;
        }
        if (startsWith(b, 0, "PK\u0003\u0004") || startsWith(b, 0, "PK\u0005\u0006")) return FileKind.ZIP;
        if (startsWith(b, 0, "Rar!\u001A\u0007")) return FileKind.RAR;
        if (b.length >= 6 && startsWith(b, 0, "7z") && u(b, 2) == 0xBC && u(b, 3) == 0xAF) return FileKind.SEVEN_ZIP;
        if (b.length >= 2 && u(b, 0) == 0x1F && u(b, 1) == 0x8B) return FileKind.GZIP;
        if (b.length >= 8 && u(b, 0) == 0xD0 && u(b, 1) == 0xCF && u(b, 2) == 0x11 && u(b, 3) == 0xE0) return FileKind.OLE;
        if (startsWith(b, 0, "BM") && b.length >= 6
                && (u(b, 2) | (u(b, 3) << 8) | (u(b, 4) << 16) | ((long) u(b, 5) << 24)) == b.length) return FileKind.BMP;

        // Text-based formats: look at the start, skipping a BOM and whitespace.
        String head = textHead(b, 4096).toLowerCase(Locale.ROOT);
        String trimmed = head.stripLeading();
        if (trimmed.startsWith("#!")) return FileKind.SHELL_SCRIPT;
        if (trimmed.startsWith("<?php") || trimmed.startsWith("<?=")) return FileKind.PHP;
        if (trimmed.startsWith("<%") || trimmed.startsWith("<jsp:")) return FileKind.JSP;
        if (trimmed.startsWith("{\\rtf")) return FileKind.RTF;
        if (trimmed.startsWith("%!ps")) return FileKind.POSTSCRIPT;
        if (trimmed.startsWith("<svg") || (trimmed.startsWith("<?xml") && head.contains("<svg"))) return FileKind.SVG;
        if (trimmed.startsWith("<!doctype html") || trimmed.startsWith("<html") || trimmed.startsWith("<script")
                || trimmed.startsWith("<head") || trimmed.startsWith("<body")) return FileKind.HTML;
        if (trimmed.startsWith("<?xml")) return FileKind.XML;
        if (trimmed.startsWith("@echo off") || head.contains("\n@echo off")) return FileKind.BATCH;
        if (looksLikeText(b)) {
            if (head.contains("powershell") || head.contains("invoke-expression") || head.contains("$env:")) {
                return FileKind.POWERSHELL;
            }
            if (head.contains("<?php")) return FileKind.PHP;
            if (head.contains("<script") || head.contains("<html")) return FileKind.HTML;
            return FileKind.TEXT;
        }
        return FileKind.UNKNOWN;
    }

    private void checkDisguise(byte[] data, String extension, FileKind actual, UploadInspectionReport report) {
        boolean supported = actual == FileKind.PDF || actual == FileKind.JPEG || actual == FileKind.PNG;
        String claimed = extension == null ? "a document" : "." + extension;

        if (!supported) {
            ThreatLevel level;
            if (actual.executable) {
                level = ThreatLevel.MALICIOUS;
            } else if (actual == FileKind.ZIP || actual == FileKind.RAR || actual == FileKind.SEVEN_ZIP
                    || actual == FileKind.GZIP || actual == FileKind.OLE || actual == FileKind.XML
                    || actual == FileKind.UNKNOWN) {
                level = ThreatLevel.SUSPICIOUS;
            } else if (actual == FileKind.TEXT && containsAnyCode(data)) {
                level = ThreatLevel.MALICIOUS;
            } else {
                level = ThreatLevel.INVALID;
            }
            boolean nameLooksSafe = extension != null && ALLOWED_EXTENSIONS.contains(extension);
            // Text pretending to be a PDF/JPG/PNG is a disguise, not an honest mistake.
            // (Other picture formats renamed to .jpg are usually honest mistakes, e.g. HEIC.)
            if (level == ThreatLevel.INVALID && nameLooksSafe && actual == FileKind.TEXT) {
                level = ThreatLevel.SUSPICIOUS;
            }
            String title = nameLooksSafe && level != ThreatLevel.INVALID
                    ? actual.label + " disguised as " + claimed
                    : "Unsupported file: " + actual.label;
            String detail = "The name claims " + claimed + " but the bytes are a " + actual.label + ". First bytes: "
                    + excerpt(data, 0, 48);

            // A PDF header hidden a little way into the file = polyglot.
            int pdfAt = indexOf(data, "%PDF-".getBytes(StandardCharsets.ISO_8859_1), 1, Math.min(data.length, 1024));
            if (pdfAt > 0) {
                detail += " A PDF header is hidden at byte " + pdfAt
                        + ", so PDF readers would still open it while other programs run the first part.";
                level = level == ThreatLevel.INVALID ? ThreatLevel.SUSPICIOUS : level;
                report.add(UploadFinding.block(level, "POLYGLOT_PREFIX", "File is two formats at once (polyglot)",
                        detail, excerpt(data, 0, pdfAt)));
            }
            if (level == ThreatLevel.INVALID) {
                report.add(UploadFinding.invalid("UNSUPPORTED_FORMAT", title, detail,
                        "Only PDF, JPG, JPEG and PNG files are allowed."
                                + (actual == FileKind.HEIC ? " iPhone HEIC photos must be exported as JPG first." : "")));
            } else {
                report.add(UploadFinding.block(level, "DISGUISED_FILE", title, detail, excerpt(data, 0, 120)));
            }
            return;
        }

        if (extension != null && ALLOWED_EXTENSIONS.contains(extension)) {
            boolean matches = (actual == FileKind.PDF && extension.equals("pdf"))
                    || (actual == FileKind.PNG && extension.equals("png"))
                    || (actual == FileKind.JPEG && (extension.equals("jpg") || extension.equals("jpeg")));
            if (!matches) {
                report.add(UploadFinding.invalid("EXTENSION_MISMATCH", "File name does not match content",
                        "Named " + claimed + " but the content is a " + actual.label + ".",
                        "The file's name does not match its contents. Please save it again as PDF, JPG or PNG."));
            }
        }
    }

    private void checkDeclaredContentType(String declared, FileKind actual, UploadInspectionReport report) {
        if (declared == null || declared.isBlank()) return;
        String d = declared.toLowerCase(Locale.ROOT).split(";")[0].trim();
        if (d.equals("application/octet-stream") || d.equals("binary/octet-stream")) return;
        boolean ok = switch (actual) {
            case PDF -> d.equals("application/pdf") || d.equals("application/x-pdf");
            case JPEG -> d.equals("image/jpeg") || d.equals("image/jpg") || d.equals("image/pjpeg");
            case PNG -> d.equals("image/png") || d.equals("image/x-png");
            default -> true; // already reported as unsupported/disguised
        };
        if (!ok) {
            report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "CONTENT_TYPE_TAMPERED",
                    "Upload request was altered",
                    "The browser normally sends a type matching the file; this request declared '" + declared
                            + "' for a " + actual.label + ". The request was crafted or modified (e.g. with a proxy tool).",
                    excerpt(declared)));
        }
    }

    // ======================================================= byte signatures

    private void scanForEmbeddedPrograms(byte[] b, int from, int to, String where, UploadInspectionReport report) {
        for (int i = Math.max(from, 1); i < to - 8; i++) {
            int c = u(b, i);
            if (c == 0x7F && b[i + 1] == 'E' && b[i + 2] == 'L' && b[i + 3] == 'F'
                    && (b[i + 4] == 1 || b[i + 4] == 2) && (b[i + 5] == 1 || b[i + 5] == 2) && b[i + 6] == 1) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "EMBEDDED_EXECUTABLE",
                        "Hidden program inside file", "A Linux executable (ELF) starts at byte " + i + " of the " + where + ".",
                        excerpt(b, i, 32)));
                return;
            }
            if (c == 'M' && b[i + 1] == 'Z' && peHeaderAt(b, i)) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "EMBEDDED_EXECUTABLE",
                        "Hidden program inside file", "A Windows executable (MZ/PE) starts at byte " + i + " of the " + where + ".",
                        excerpt(b, i, 32)));
                return;
            }
            if ((c == 0xCF || c == 0xCE) && u(b, i + 1) == 0xFA && u(b, i + 2) == 0xED && u(b, i + 3) == 0xFE
                    && (u(b, i + 7) == 0x01 && (u(b, i + 4) == 0x07 || u(b, i + 4) == 0x0C))) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "EMBEDDED_EXECUTABLE",
                        "Hidden program inside file", "A macOS executable (Mach-O) starts at byte " + i + " of the " + where + ".",
                        excerpt(b, i, 32)));
                return;
            }
        }
    }

    private static boolean peHeaderAt(byte[] b, int mz) {
        if (mz + 0x40 > b.length) return false;
        long lfanew = u(b, mz + 0x3C) | (u(b, mz + 0x3D) << 8) | (u(b, mz + 0x3E) << 16) | ((long) u(b, mz + 0x3F) << 24);
        if (lfanew < 0x40 || lfanew > 4096) return false;
        int pe = (int) (mz + lfanew);
        return pe + 4 <= b.length && b[pe] == 'P' && b[pe + 1] == 'E' && b[pe + 2] == 0 && b[pe + 3] == 0;
    }

    private void scanForArchivePolyglot(byte[] b, UploadInspectionReport report) {
        if (identify(b) == FileKind.ZIP) return; // reported as unsupported already
        byte[] local = {'P', 'K', 3, 4};
        byte[] end = {'P', 'K', 5, 6};
        int localAt = indexOf(b, local, 0, b.length);
        int endAt = lastIndexOf(b, end, Math.max(0, b.length - 65_557));
        if (localAt >= 0 && endAt > localAt) {
            report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "HIDDEN_ARCHIVE",
                    "ZIP archive hidden inside file (polyglot)",
                    "A complete ZIP archive (start at byte " + localAt + ", directory at byte " + endAt
                            + ") is packed into the document, e.g. a JAR/ZIP of scripts that opens as an image. Contents: "
                            + zipEntryNames(b, localAt),
                    excerpt(b, localAt, 60)));
        }
        int rar = indexOf(b, "Rar!\u001A\u0007".getBytes(StandardCharsets.ISO_8859_1), 1, b.length);
        if (rar > 0) {
            report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "HIDDEN_ARCHIVE",
                    "RAR archive hidden inside file", "A RAR archive header was found at byte " + rar + ".", excerpt(b, rar, 32)));
        }
        byte[] sevenZ = {'7', 'z', (byte) 0xBC, (byte) 0xAF, 0x27, 0x1C};
        int sz = indexOf(b, sevenZ, 1, b.length);
        if (sz > 0) {
            report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "HIDDEN_ARCHIVE",
                    "7-Zip archive hidden inside file", "A 7-Zip archive header was found at byte " + sz + ".", excerpt(b, sz, 32)));
        }
    }

    private static String zipEntryNames(byte[] b, int start) {
        List<String> names = new ArrayList<>();
        int i = start;
        while (i >= 0 && i + 30 < b.length && names.size() < 10) {
            int nameLen = u(b, i + 26) | (u(b, i + 27) << 8);
            if (i + 30 + nameLen <= b.length) {
                names.add(new String(b, i + 30, nameLen, StandardCharsets.UTF_8));
            }
            i = indexOf(b, new byte[]{'P', 'K', 3, 4}, i + 4, b.length);
        }
        return names.isEmpty() ? "(unreadable)" : String.join(", ", names);
    }

    /** Looks for script / web shell / injection text in a region that is not pixel data. */
    private void scanCode(byte[] b, int from, int to, String where, UploadInspectionReport report) {
        if (to - from < 5) return;
        scanEncodedPayloads(b, from, to, where, report);
        byte[] lower = new byte[to - from];
        for (int i = from; i < to; i++) {
            byte c = b[i];
            lower[i - from] = (c >= 'A' && c <= 'Z') ? (byte) (c + 32) : c;
        }
        for (CodePattern cp : CODE_PATTERNS) {
            byte[] needle = cp.text.getBytes(StandardCharsets.ISO_8859_1);
            int at = indexOf(lower, needle, 0, lower.length);
            if (at >= 0) {
                String code = switch (cp.family) {
                    case SHELL -> "SHELL_SCRIPT_CONTENT";
                    case WINDOWS -> "WINDOWS_SCRIPT_CONTENT";
                    case SERVER_CODE -> "WEB_SHELL_CONTENT";
                    case BROWSER -> "HTML_SCRIPT_CONTENT";
                    case INJECTION -> "INJECTION_PAYLOAD";
                };
                report.add(UploadFinding.block(cp.level, code, cp.family.label + " found in " + where,
                        "'" + cp.text.trim() + "' (" + cp.meaning + ") at byte " + (from + at) + " of the " + where + ".",
                        excerpt(b, Math.max(from, from + at - 20), 120)));
            }
        }
    }

    private static final Pattern BASE64_RUN = Pattern.compile("[A-Za-z0-9+/]{120,}={0,2}");

    /**
     * Text regions sometimes carry a payload as Base64 so that no keyword is
     * visible. Long Base64 runs are decoded and the result is checked for
     * programs and code. (Legitimate Base64, e.g. XMP thumbnails, decodes to
     * plain image data and passes.)
     */
    private void scanEncodedPayloads(byte[] b, int from, int to, String where, UploadInspectionReport report) {
        if (to - from < 120 || report.has("ENCODED_PAYLOAD")) return;
        Matcher m = BASE64_RUN.matcher(new String(b, from, to - from, StandardCharsets.ISO_8859_1));
        int runs = 0;
        while (m.find() && runs++ < 50) {
            String run = m.group();
            byte[] decoded;
            try {
                int usable = run.length() - (run.length() % 4);
                decoded = java.util.Base64.getDecoder().decode(run.substring(0, Math.min(usable, 2_000_000)));
            } catch (IllegalArgumentException ex) {
                continue;
            }
            FileKind kind = identify(decoded);
            boolean code = containsAnyCode(decoded);
            if (kind.executable || code) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "ENCODED_PAYLOAD",
                        "Base64-encoded payload hidden in " + where,
                        "A Base64 block of " + run.length() + " characters at byte " + (from + m.start()) + " of the "
                                + where + " decodes to " + (kind.executable ? "a " + kind.label : "script/command text")
                                + ". Encoding is used to hide code from scanners.",
                        excerpt(decoded, 0, 120)));
                return;
            }
        }
    }

    private static boolean containsAnyCode(byte[] b) {
        String s = new String(b, 0, Math.min(b.length, 65536), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        for (CodePattern cp : CODE_PATTERNS) if (s.contains(cp.text)) return true;
        return false;
    }

    // ===================================================================== JPEG

    private void inspectJpeg(byte[] b, UploadInspectionReport report) {
        int end;
        try {
            end = walkJpeg(b, 0, report, "image");
        } catch (IllegalArgumentException ex) {
            report.add(UploadFinding.invalid("DAMAGED_IMAGE", "Damaged JPEG structure", ex.getMessage(),
                    "The image file is damaged. Please take the photo or scan again."));
            return;
        }
        inspectJpegTrailer(b, end, report);
        decodeImage(b, report);
    }

    /** Walks JPEG markers; scans metadata segments for code; returns the offset just after EOI. */
    private int walkJpeg(byte[] b, int start, UploadInspectionReport report, String where) {
        if (u(b, start) != 0xFF || u(b, start + 1) != 0xD8) throw new IllegalArgumentException("Missing JPEG start marker.");
        int i = start + 2;
        int segments = 0;
        while (i < b.length) {
            if (++segments > 10_000) throw new IllegalArgumentException("Too many JPEG segments.");
            if (u(b, i) != 0xFF) throw new IllegalArgumentException("Invalid JPEG marker at byte " + i + ".");
            while (i < b.length && u(b, i) == 0xFF) i++; // fill bytes
            if (i >= b.length) break;
            int marker = u(b, i++);
            if (marker == 0xD9) return i;                                  // EOI
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) continue; // no length
            if (i + 2 > b.length) throw new IllegalArgumentException("Truncated JPEG segment.");
            int len = (u(b, i) << 8) | u(b, i + 1);
            if (len < 2 || i + len > b.length) throw new IllegalArgumentException("JPEG segment length out of range at byte " + i + ".");
            int payloadStart = i + 2;
            int payloadEnd = i + len;
            if ((marker >= 0xE0 && marker <= 0xEF) || marker == 0xFE) {
                String seg = marker == 0xFE ? "comment" : "APP" + (marker - 0xE0) + " metadata";
                scanCode(b, payloadStart, payloadEnd, "JPEG " + seg + " of the " + where, report);
                scanForEmbeddedPrograms(b, payloadStart, payloadEnd, "JPEG " + seg, report);
            }
            i = payloadEnd;
            if (marker == 0xDA) { // start of scan: skip entropy-coded data
                while (i + 1 < b.length) {
                    if (u(b, i) == 0xFF) {
                        int next = u(b, i + 1);
                        if (next != 0x00 && !(next >= 0xD0 && next <= 0xD7) && next != 0xFF) break;
                    }
                    i++;
                }
            }
        }
        throw new IllegalArgumentException("JPEG end marker missing (file truncated).");
    }

    private void inspectJpegTrailer(byte[] b, int end, UploadInspectionReport report) {
        int i = end;
        int extraImages = 0;
        while (i < b.length) {
            int pad = i;
            while (pad < b.length && (b[pad] == 0 || u(b, pad) == 0xFF && (pad + 1 >= b.length || u(b, pad + 1) != 0xD8))) pad++;
            if (pad >= b.length) return; // only padding
            i = pad;
            // Extra JPEGs after the main one (phone "MPF" depth/preview images) are normal.
            if (u(b, i) == 0xFF && i + 1 < b.length && u(b, i + 1) == 0xD8 && extraImages < 8) {
                try {
                    i = walkJpeg(b, i, report, "extra image after the main photo");
                    extraImages++;
                    continue;
                } catch (IllegalArgumentException ex) {
                    // fall through: treat as hidden data
                }
            }
            byte[] trailer = java.util.Arrays.copyOfRange(b, i, b.length);
            // Google/Samsung "motion photo" video and Samsung SEF trailer are normal phone data.
            if (startsWith(trailer, 4, "ftyp") && isIsoBmff(trailer) && containsAscii(b, 0, end, "MotionPhoto", "MicroVideo")) {
                report.add(UploadFinding.note("MOTION_PHOTO_VIDEO", "Motion-photo video attached",
                        trailer.length + " bytes of phone video after the image (removed when saved).", null));
                scanForEmbeddedPrograms(b, i, b.length, "motion-photo video", report);
                return;
            }
            if (b.length - i >= 8 && startsWith(b, b.length - 4, "SEFT") && validSamsungTrailer(b, i)) {
                report.add(UploadFinding.note("SAMSUNG_TRAILER", "Samsung camera data",
                        trailer.length + " bytes of Samsung camera metadata after the image (removed when saved).", null));
                scanCode(b, i, b.length, "Samsung camera data", report);
                scanForEmbeddedPrograms(b, i, b.length, "Samsung camera data", report);
                return;
            }
            hiddenData(b, i, "JPEG", "end-of-image marker", report);
            return;
        }
    }

    // ====================================================================== PNG

    private void inspectPng(byte[] b, UploadInspectionReport report) {
        int i = 8;
        boolean sawIhdr = false;
        long ancillaryBytes = 0;
        int chunks = 0;
        CRC32 crc = new CRC32();
        while (true) {
            if (++chunks > 100_000 || i + 12 > b.length) {
                report.add(UploadFinding.invalid("DAMAGED_IMAGE", "Damaged PNG structure",
                        "PNG ends without an IEND chunk (truncated) at byte " + i + ".",
                        "The image file is damaged. Please take the photo or scan again."));
                return;
            }
            long len = ((long) u(b, i) << 24) | (u(b, i + 1) << 16) | (u(b, i + 2) << 8) | u(b, i + 3);
            String type = new String(b, i + 4, 4, StandardCharsets.ISO_8859_1);
            if (len > b.length || i + 12 + len > b.length || !type.matches("[A-Za-z]{4}")) {
                report.add(UploadFinding.invalid("DAMAGED_IMAGE", "Damaged PNG structure",
                        "Chunk '" + excerpt(type) + "' at byte " + i + " has an invalid length or name.",
                        "The image file is damaged. Please take the photo or scan again."));
                return;
            }
            int dataStart = i + 8;
            int dataEnd = (int) (dataStart + len);
            crc.reset();
            crc.update(b, i + 4, (int) (4 + len));
            long stored = ((long) u(b, dataEnd) << 24) | (u(b, dataEnd + 1) << 16) | (u(b, dataEnd + 2) << 8) | u(b, dataEnd + 3);
            if (crc.getValue() != stored) {
                report.add(UploadFinding.invalid("DAMAGED_IMAGE", "Damaged PNG structure",
                        "Checksum of chunk '" + type + "' at byte " + i + " is wrong (data was altered after saving).",
                        "The image file is damaged. Please take the photo or scan again."));
                return;
            }
            if (!sawIhdr && !type.equals("IHDR")) {
                report.add(UploadFinding.invalid("DAMAGED_IMAGE", "Damaged PNG structure", "First chunk is not IHDR.",
                        "The image file is damaged. Please take the photo or scan again."));
                return;
            }
            sawIhdr = true;

            switch (type) {
                case "IHDR", "PLTE", "IDAT" -> { /* pixel data: not scanned for text */ }
                case "IEND" -> {
                    int after = dataEnd + 4;
                    if (after < b.length) {
                        int pad = after;
                        while (pad < b.length && b[pad] == 0) pad++;
                        if (pad < b.length) hiddenData(b, after, "PNG", "IEND end chunk", report);
                    }
                    if (ancillaryBytes > 1024 * 1024) {
                        report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "OVERSIZED_METADATA",
                                "Unusually large hidden metadata",
                                ancillaryBytes + " bytes stored in non-image PNG chunks (payload hiding place).", null));
                    }
                    decodeImage(b, report);
                    return;
                }
                case "tEXt" -> {
                    ancillaryBytes += len;
                    scanCode(b, dataStart, dataEnd, "PNG text metadata", report);
                }
                case "zTXt" -> {
                    ancillaryBytes += len;
                    int nul = indexOf(b, new byte[]{0}, dataStart, dataEnd);
                    if (nul > 0 && nul + 2 <= dataEnd) {
                        byte[] text = inflate(b, nul + 2, dataEnd, report, "compressed PNG text metadata");
                        if (text != null) scanCode(text, 0, text.length, "compressed PNG text metadata", report);
                    }
                }
                case "iTXt" -> {
                    ancillaryBytes += len;
                    int nul = indexOf(b, new byte[]{0}, dataStart, dataEnd);
                    if (nul > 0 && nul + 3 <= dataEnd) {
                        boolean compressed = b[nul + 1] == 1;
                        int p = indexOf(b, new byte[]{0}, nul + 3, dataEnd); // language tag
                        p = p < 0 ? -1 : indexOf(b, new byte[]{0}, p + 1, dataEnd); // translated keyword
                        if (p >= 0) {
                            if (compressed) {
                                byte[] text = inflate(b, p + 1, dataEnd, report, "compressed PNG text metadata");
                                if (text != null) scanCode(text, 0, text.length, "compressed PNG text metadata", report);
                            } else {
                                scanCode(b, p + 1, dataEnd, "PNG text metadata", report);
                            }
                        }
                    }
                }
                default -> {
                    if (Character.isUpperCase(type.charAt(0))) {
                        report.add(UploadFinding.invalid("DAMAGED_IMAGE", "Unknown critical PNG chunk",
                                "Chunk '" + type + "' at byte " + i + " is not a standard PNG chunk.",
                                "The image file is damaged. Please take the photo or scan again."));
                        return;
                    }
                    ancillaryBytes += len;
                    scanCode(b, dataStart, dataEnd, "PNG '" + type + "' chunk", report);
                    scanForEmbeddedPrograms(b, dataStart, dataEnd, "PNG '" + type + "' chunk", report);
                    boolean known = Set.of("gAMA", "cHRM", "sRGB", "iCCP", "bKGD", "pHYs", "sBIT", "sPLT", "hIST",
                            "tIME", "tRNS", "eXIf", "acTL", "fcTL", "fdAT", "cICP", "mDCv", "cLLi", "iDOT").contains(type);
                    if (!known && len > 64 * 1024) {
                        report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "HIDDEN_DATA_CHUNK",
                                "Large private data block in image",
                                "Non-standard chunk '" + type + "' at byte " + i + " holds " + len
                                        + " bytes that are not part of the picture.", excerpt(b, dataStart, 64)));
                    }
                }
            }
            i = dataEnd + 4;
        }
    }

    private byte[] inflate(byte[] b, int from, int to, UploadInspectionReport report, String where) {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(b, from, to - from);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                out.write(buf, 0, n);
                if (out.size() > MAX_TEXT_CHUNK_INFLATED) {
                    report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "DECOMPRESSION_BOMB",
                            "Decompression bomb", "The " + where + " expands to more than "
                                    + MAX_TEXT_CHUNK_INFLATED + " bytes from " + (to - from) + " bytes.", null));
                    return null;
                }
            }
            return out.toByteArray();
        } catch (DataFormatException ex) {
            return null;
        } finally {
            inflater.end();
        }
    }

    // =================================================================== images

    private void hiddenData(byte[] b, int at, String format, String marker, UploadInspectionReport report) {
        int len = b.length - at;
        byte[] trailer = java.util.Arrays.copyOfRange(b, at, b.length);
        FileKind kind = identify(trailer);
        report.add(UploadFinding.block(
                kind.executable ? ThreatLevel.MALICIOUS : ThreatLevel.SUSPICIOUS,
                "HIDDEN_DATA_AFTER_END",
                "Data hidden after the end of the " + format,
                len + " bytes were appended after the " + format + " " + marker + " at byte " + at
                        + ". Viewers ignore it, so it is a hiding place for a payload. It looks like: " + kind.label + ".",
                excerpt(b, at, 120)));
        scanCode(b, at, b.length, "data hidden after the " + format, report);
        scanForEmbeddedPrograms(b, at, b.length, "data hidden after the " + format, report);
    }

    private void decodeImage(byte[] bytes, UploadInspectionReport report) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = input == null ? Collections.emptyIterator() : ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                report.add(UploadFinding.invalid("DAMAGED_IMAGE", "Unreadable image", "No decoder accepts this image.",
                        "The image could not be read. Please upload a standard JPG or PNG."));
                return;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                reader.addIIOReadWarningListener((source, warning) -> {
                    throw new IllegalArgumentException("Image data is damaged or incomplete: " + warning);
                });
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                long pixels = (long) w * h;
                if (w < 1 || h < 1 || pixels > MAX_IMAGE_PIXELS) {
                    boolean bomb = pixels > 0 && pixels / Math.max(1, bytes.length) > 2000;
                    if (bomb) {
                        report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "DECOMPRESSION_BOMB",
                                "Image decompression bomb",
                                "The image claims " + w + " x " + h + " pixels (" + pixels + ") in only " + bytes.length
                                        + " bytes; decoding it would exhaust server memory.", null));
                    } else {
                        report.add(UploadFinding.invalid("IMAGE_TOO_LARGE", "Image dimensions too large",
                                w + " x " + h + " pixels exceeds the " + MAX_IMAGE_PIXELS + " pixel limit.",
                                "The image resolution is too high. Please upload a smaller photo or scan."));
                    }
                    return;
                }
                BufferedImage decoded = reader.read(0);
                if (decoded == null) throw new IllegalArgumentException("Image cannot be decoded.");
                decoded.flush();
            } finally {
                reader.dispose();
            }
        } catch (RuntimeException | IOException ex) {
            report.add(UploadFinding.invalid("DAMAGED_IMAGE", "Damaged image data",
                    "The image could not be decoded: " + ex.getMessage(),
                    "The image file is damaged. Please take the photo or scan again."));
        }
    }

    // ====================================================================== PDF

    private void inspectPdf(byte[] b, UploadInspectionReport report) {
        // 1. Raw-level checks that do not depend on the parser.
        int eof = lastIndexOf(b, "%%EOF".getBytes(StandardCharsets.ISO_8859_1), 0);
        if (eof < 0) {
            report.add(UploadFinding.invalid("DAMAGED_PDF", "Damaged PDF", "No %%EOF end marker.",
                    "The PDF is damaged or incomplete. Please save or download it again."));
        } else {
            int after = eof + 5;
            int pad = after;
            while (pad < b.length && (b[pad] == '\r' || b[pad] == '\n' || b[pad] == ' ' || b[pad] == '\t' || b[pad] == 0)) pad++;
            if (pad < b.length && b.length - after > 0) {
                hiddenData(b, pad, "PDF", "%%EOF end marker", report);
            }
        }
        checkObfuscatedNames(b, report);
        scanCode(blankStreamContents(b), 0, b.length, "PDF structure", report);

        // 2. Parse and walk every object.
        PDDocument pdf;
        try {
            pdf = Loader.loadPDF(b);
        } catch (InvalidPasswordException ex) {
            report.add(UploadFinding.invalid("PDF_PASSWORD_PROTECTED", "Password-protected PDF",
                    "The PDF needs a password to open, so its contents cannot be inspected.",
                    "This PDF is password protected. Please remove the password (for e-Aadhaar: open it, then "
                            + "'Print > Save as PDF') and upload it again."));
            return;
        } catch (IOException | RuntimeException ex) {
            report.add(UploadFinding.invalid("DAMAGED_PDF", "Damaged PDF", "PDF could not be parsed: " + ex.getMessage(),
                    "The PDF is damaged. Please save or download it again."));
            return;
        } catch (StackOverflowError ex) {
            report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_TOO_COMPLEX", "PDF nesting too deep",
                    "The PDF is nested so deeply that the parser ran out of stack - a known parser-crash technique.", null));
            return;
        }
        try (pdf) {
            int pages = pdf.getNumberOfPages();
            if (pages < 1 || pages > MAX_PDF_PAGES) {
                report.add(UploadFinding.invalid("PDF_PAGE_LIMIT", "Too many pages",
                        "PDF has " + pages + " pages (allowed 1-" + MAX_PDF_PAGES + ").",
                        "The PDF must have between 1 and " + MAX_PDF_PAGES + " pages."));
            }
            PdfWalk walk = new PdfWalk(report);
            COSDocument cos = pdf.getDocument();
            walk.visit(cos.getTrailer(), "trailer");
            for (COSObjectKey key : new ArrayList<>(cos.getXrefTable().keySet())) {
                if (walk.limitReached()) break;
                COSObject object = cos.getObjectFromPool(key);
                walk.visit(object, "object " + key.getNumber());
            }
            rawPdfKeywords(b, report);
        } catch (IOException | RuntimeException | StackOverflowError ex) {
            report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_INSPECTION_FAILED",
                    "PDF structure could not be fully inspected",
                    "Inspection stopped: " + ex.getClass().getSimpleName() + " " + ex.getMessage()
                            + ". Files that cannot be fully checked are refused.", null));
        }
    }

    /** Walks every PDF object looking for active content. */
    private final class PdfWalk {
        private final UploadInspectionReport report;
        private final Set<COSBase> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Map<COSStream, String> embeddedNames = new IdentityHashMap<>();
        private final Set<COSStream> embeddedDone = Collections.newSetFromMap(new IdentityHashMap<>());
        private long decodedTotal;
        private long embeddedTotal;
        private long pixelTotal;
        private int count;

        PdfWalk(UploadInspectionReport report) { this.report = report; }

        boolean limitReached() {
            if (count > MAX_PDF_OBJECTS) {
                report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_TOO_COMPLEX", "PDF has too many objects",
                        "More than " + MAX_PDF_OBJECTS + " objects (resource-exhaustion attempt).", null));
                return true;
            }
            return false;
        }

        private int depth;

        void visit(COSBase base, String where) throws IOException {
            if (base == null || limitReached()) return;
            if (depth > 400) {
                report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_TOO_COMPLEX", "PDF nesting too deep",
                        "Objects are nested more than 400 levels deep at " + where + " (crafted to crash parsers).", null));
                return;
            }
            depth++;
            try {
                visitInner(base, where);
            } finally {
                depth--;
            }
        }

        private void visitInner(COSBase base, String where) throws IOException {
            if (base instanceof COSObject indirect) {
                visit(indirect.getObject(), where);
                return;
            }
            if (!visited.add(base)) return;
            count++;

            if (base instanceof COSString s) {
                byte[] v = s.getBytes();
                if (v.length >= 5) scanCode(v, 0, v.length, "PDF text value in " + where, report);
                return;
            }
            if (base instanceof COSArray array) {
                for (int i = 0; i < array.size(); i++) visit(array.get(i), where);
                return;
            }
            if (!(base instanceof COSDictionary dict)) return;

            checkDictionary(dict, where);

            if (dict instanceof COSStream stream) inspectStream(stream, where);

            for (COSName key : new ArrayList<>(dict.keySet())) {
                visit(dict.getItem(key), where + " /" + key.getName());
            }
        }

        private void checkDictionary(COSDictionary d, String where) throws IOException {
            String s = nameOf(d.getDictionaryObject(COSName.S));
            String type = nameOf(d.getDictionaryObject(COSName.TYPE));
            String subtype = nameOf(d.getDictionaryObject(COSName.SUBTYPE));

            if ("JavaScript".equals(s) || d.containsKey(COSName.JS)) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "PDF_JAVASCRIPT", "JavaScript inside PDF",
                        "A JavaScript action in " + where + ". It runs automatically in PDF readers.",
                        excerpt(textOf(d.getDictionaryObject(COSName.JS)))));
            }
            if ("Launch".equals(s)) {
                COSBase win = d.getDictionaryObject(COSName.getPDFName("Win"));
                String target = fileSpecName(d.getDictionaryObject(COSName.F));
                if (win instanceof COSDictionary w) {
                    target = textOf(w.getDictionaryObject(COSName.F)) + " " + textOf(w.getDictionaryObject(COSName.getPDFName("P")));
                }
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "PDF_LAUNCH_ACTION",
                        "PDF tries to run a program", "A Launch action in " + where
                                + " starts an external program or file on the reader's computer.", excerpt(target)));
            }
            if ("SubmitForm".equals(s)) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "PDF_SUBMIT_FORM",
                        "PDF sends data to another server", "A SubmitForm action in " + where + " posts data to: "
                                + fileSpecName(d.getDictionaryObject(COSName.F)), excerpt(fileSpecName(d.getDictionaryObject(COSName.F)))));
            }
            if ("ImportData".equals(s)) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "PDF_IMPORT_DATA", "PDF imports outside data",
                        "An ImportData action in " + where + " loads data from: " + fileSpecName(d.getDictionaryObject(COSName.F)), null));
            }
            if ("GoToR".equals(s) || "GoToE".equals(s)) {
                report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_REMOTE_GOTO", "PDF opens another document",
                        "A " + s + " action in " + where + " opens: " + fileSpecName(d.getDictionaryObject(COSName.F))
                                + " (can leak credentials via network paths).", excerpt(fileSpecName(d.getDictionaryObject(COSName.F)))));
            }
            if ("Rendition".equals(s) || "Movie".equals(s) || "Sound".equals(s) || "RichMediaExecute".equals(s)
                    || "RichMedia".equals(subtype) || "Movie".equals(subtype) || "Sound".equals(subtype)
                    || "Screen".equals(subtype) || "3D".equals(subtype) || d.containsKey(COSName.getPDFName("RichMediaContent"))) {
                report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_MULTIMEDIA",
                        "Multimedia / Flash / 3D content in PDF",
                        "Element " + firstNonNull(s, subtype, "RichMedia") + " in " + where
                                + " - media players inside PDF readers are a frequent exploit target.", null));
            }
            if ("URI".equals(s)) {
                String uri = textOf(d.getDictionaryObject(COSName.URI)).trim();
                String scheme = uri.toLowerCase(Locale.ROOT);
                if (scheme.startsWith("javascript:") || scheme.startsWith("vbscript:") || scheme.startsWith("file:")
                        || scheme.startsWith("data:") || scheme.startsWith("\\\\") || scheme.startsWith("smb:")) {
                    report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "PDF_DANGEROUS_LINK", "Dangerous link in PDF",
                            "A link in " + where + " uses '" + scheme.split("[:\\\\]")[0] + "' which runs code or reaches local/network files.",
                            excerpt(uri)));
                } else {
                    report.add(UploadFinding.note("PDF_WEB_LINK", "Web link in PDF",
                            "A web link in " + where + " (links are removed from the saved copy).", excerpt(uri)));
                }
            }
            if (d.containsKey(COSName.getPDFName("XFA")) || COSBoolean.TRUE.equals(d.getDictionaryObject(COSName.getPDFName("NeedsRendering")))) {
                report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_XFA_FORM", "Dynamic XFA form in PDF",
                        "An XFA form in " + where + " - XFA forms can contain scripts and are not used in identity documents.", null));
            }
            if (d.containsKey(COSName.getPDFName("EmbeddedFiles")) || d.containsKey(COSName.EF)
                    || "EmbeddedFile".equals(type) || "FileAttachment".equals(subtype)) {
                if (d.containsKey(COSName.EF) && d.getDictionaryObject(COSName.EF) instanceof COSDictionary ef) {
                    String name = fileSpecName(d);
                    for (COSName k : ef.keySet()) {
                        if (ef.getDictionaryObject(k) instanceof COSStream st) embeddedNames.put(st, name);
                    }
                }
                if (!report.has("PDF_EMBEDDED_FILE")) {
                    report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_EMBEDDED_FILE",
                            "Hidden file attached inside PDF",
                            "The PDF carries an attached file (" + where + "). Identity documents never need attachments; "
                                    + "this is a common way to smuggle scripts and programs.", null));
                }
            }
            if (d.containsKey(COSName.OPEN_ACTION) || d.containsKey(COSName.AA)) {
                COSBase action = d.getDictionaryObject(d.containsKey(COSName.OPEN_ACTION) ? COSName.OPEN_ACTION : COSName.AA);
                if (!(action instanceof COSArray)) { // an array is just "open at page X"
                    report.add(UploadFinding.note("PDF_AUTO_ACTION", "Automatic action on open",
                            "The PDF defines an automatic action at " + where + " (inspected separately).", null));
                }
            }
            String filter = nameOf(d.getDictionaryObject(COSName.FILTER));
            if ("JBIG2Decode".equals(filter)) {
                report.add(UploadFinding.note("PDF_JBIG2", "JBIG2 image compression",
                        "JBIG2 images (common in scanners) were historically exploited; the image is re-checked when saved.", null));
            }
        }

        private void inspectStream(COSStream stream, String where) throws IOException {
            String subtype = nameOf(stream.getDictionaryObject(COSName.SUBTYPE));
            String type = nameOf(stream.getDictionaryObject(COSName.TYPE));
            boolean image = "Image".equals(subtype);
            boolean font = stream.containsKey(COSName.LENGTH1) || stream.containsKey(COSName.LENGTH2)
                    || "Type1C".equals(subtype) || "CIDFontType0C".equals(subtype) || "OpenType".equals(subtype);
            boolean embedded = "EmbeddedFile".equals(type) || embeddedNames.containsKey(stream);

            if (image) {
                long w = stream.getInt(COSName.WIDTH, 0);
                long h = stream.getInt(COSName.HEIGHT, 0);
                if (w * h > 4 * MAX_IMAGE_PIXELS) {
                    report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "DECOMPRESSION_BOMB", "Oversized image inside PDF",
                            "Image in " + where + " claims " + w + " x " + h + " pixels.", null));
                    return;
                }
                // Pixel data is not text-scanned, but EVERY encoding layer must decode
                // completely, with nothing hidden after any layer's end.
                long pixelLimit = Math.max(MAX_DECODED_STREAM_BYTES, w * h * MAX_PIXEL_BYTES_PER_PIXEL + h);
                pixelLimit = Math.min(pixelLimit, Math.max(0, MAX_DECODED_PIXEL_TOTAL_BYTES - pixelTotal));
                PdfStreamLayers.Result layers = PdfStreamLayers.verify(stream, true, MAX_BYTES,
                        MAX_DECODED_STREAM_BYTES, pixelLimit);
                if (layers.tooLarge()) {
                    report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "DECOMPRESSION_BOMB", "Oversized image inside PDF",
                            "Image data in " + where + " " + layers.problem() + ".", null));
                    return;
                }
                if (layers.problem() != null) {
                    report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_STREAM_NOT_INSPECTABLE",
                            "PDF image that cannot be fully inspected",
                            "Image data in " + where + " " + layers.problem() + ".", null));
                    return;
                }
                pixelTotal += Math.max(0, w * h);
                byte[] raw = layers.jpegData(); // set when the last layer is JPEG (alone or after other layers)
                if (raw != null) {
                    try {
                        int start = 0;
                        while (start < raw.length && (raw[start] == '\r' || raw[start] == '\n' || raw[start] == ' ')) start++;
                        int end = walkJpeg(raw, start, report, "JPEG image in " + where);
                        int pad = end;
                        while (pad < raw.length && (raw[pad] == 0 || raw[pad] == '\r' || raw[pad] == '\n'
                                || raw[pad] == ' ' || (raw[pad] & 0xFF) == 0xFF)) pad++;
                        if (pad < raw.length) {
                            hiddenData(raw, pad, "JPEG image inside the PDF (" + where + ")", "end-of-image marker", report);
                        }
                    } catch (IllegalArgumentException ex) {
                        report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_STREAM_NOT_INSPECTABLE",
                                "PDF image that cannot be fully inspected",
                                "JPEG image in " + where + " is malformed: " + ex.getMessage(), null));
                    } catch (RuntimeException ex) {
                        report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_STREAM_NOT_INSPECTABLE",
                                "PDF image that cannot be fully inspected",
                                "JPEG image in " + where + " could not be read: " + ex.getClass().getSimpleName(), null));
                    }
                }
                return; // pixel data itself is not scanned for text
            }

            // Everything that is not pixel data must be decoded COMPLETELY,
            // otherwise part of it would go uninspected.
            // Each layer of a filter chain (e.g. [/ASCII85Decode /FlateDecode]) is verified
            // independently; unknown filters or layers that cannot be verified are refused.
            PdfStreamLayers.Result layers = PdfStreamLayers.verify(stream, false, MAX_BYTES,
                    MAX_DECODED_STREAM_BYTES, MAX_DECODED_STREAM_BYTES);
            if (layers.tooLarge()) {
                report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "DECOMPRESSION_BOMB", "PDF decompression bomb",
                        "Compressed data in " + where + " " + layers.problem() + ".", null));
                return;
            }
            if (layers.problem() != null) {
                report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_STREAM_NOT_INSPECTABLE",
                        "PDF content that cannot be fully inspected",
                        "Data in " + where + " " + layers.problem()
                                + ". PDF readers may still show it, so content that cannot be checked is refused.", null));
                return;
            }
            byte[] decoded;
            try (InputStream in = stream.createInputStream()) {
                decoded = in.readNBytes(MAX_DECODED_STREAM_BYTES + 1);
            } catch (IOException | RuntimeException ex) {
                report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_STREAM_NOT_INSPECTABLE",
                        "PDF content that cannot be fully inspected",
                        "Data in " + where + " could not be decoded (" + ex.getClass().getSimpleName() + ": "
                                + ex.getMessage() + "), so its contents could not be checked.", null));
                return;
            }
            if (decoded.length > MAX_DECODED_STREAM_BYTES || (decodedTotal += decoded.length) > MAX_DECODED_TOTAL_BYTES) {
                report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "DECOMPRESSION_BOMB", "PDF decompression bomb",
                        "Compressed data in " + where + " expands beyond the safe limit.", null));
                return;
            }
            scanForEmbeddedPrograms(decoded, 0, decoded.length, "PDF stream " + where, report);
            if (!font) scanCode(decoded, 0, decoded.length, "PDF stream " + where, report);

            if (embedded && embeddedDone.add(stream)) {
                // The attachment is kept WHOLE (it is at most MAX_DECODED_STREAM_BYTES,
                // larger ones were refused above), so the antivirus scans all of it.
                byte[] file = decoded;
                FileKind kind = identify(file);
                String name = embeddedNames.getOrDefault(stream, "(unnamed)");
                embeddedTotal += file.length;
                if (embeddedTotal > MAX_EMBEDDED_TOTAL_BYTES) {
                    report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "PDF_ATTACHMENTS_TOO_LARGE_TO_SCAN",
                            "Attachments too large to scan completely",
                            "Attachments inside the PDF total more than " + MAX_EMBEDDED_TOTAL_BYTES
                                    + " bytes; '" + name + "' (" + file.length + " bytes) and later ones could not be "
                                    + "antivirus-scanned in full.", null));
                } else {
                    report.addEmbeddedFile(new EmbeddedFile(name, file, kind.label));
                }
                if (kind.executable) {
                    report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "PDF_EMBEDDED_PROGRAM",
                            "Program/script attached inside PDF",
                            "Attachment '" + name + "' (" + file.length + " bytes) is a " + kind.label + ".",
                            excerpt(file, 0, 120)));
                }
            }
        }

    }

    private void checkObfuscatedNames(byte[] b, UploadInspectionReport report) {
        Matcher m = PDF_HEX_NAME.matcher(new String(b, StandardCharsets.ISO_8859_1));
        int found = 0;
        while (m.find() && found++ < 10_000) {
            String raw = m.group(1);
            StringBuilder decoded = new StringBuilder();
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c == '#' && i + 3 <= raw.length()) {
                    try {
                        decoded.append((char) Integer.parseInt(raw.substring(i + 1, i + 3), 16));
                        i += 2;
                        continue;
                    } catch (RuntimeException ignored) {
                        // not a hex escape
                    }
                }
                decoded.append(c);
            }
            if (DANGEROUS_PDF_NAMES.contains(decoded.toString())) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "PDF_OBFUSCATED_KEYWORD",
                        "Disguised PDF keyword", "'/" + raw + "' decodes to '/" + decoded
                                + "' - hex-escaping a keyword is only done to slip past security scanners.",
                        excerpt("/" + raw)));
                return;
            }
        }
    }

    /**
     * Backup check on the raw file text (outside streams). Catches active
     * content that the parser does not show, for example JavaScript kept in an
     * older, replaced revision of an object or in an unreferenced object.
     */
    private void rawPdfKeywords(byte[] b, UploadInspectionReport report) {
        byte[] text = blankStreamContents(b);
        String[][] keys = {
                {"/JavaScript", "PDF_JAVASCRIPT", "MALICIOUS", "JavaScript inside PDF"},
                {"/JS", "PDF_JAVASCRIPT", "MALICIOUS", "JavaScript inside PDF"},
                {"/Launch", "PDF_LAUNCH_ACTION", "MALICIOUS", "PDF tries to run a program"},
                {"/SubmitForm", "PDF_SUBMIT_FORM", "MALICIOUS", "PDF sends data to another server"},
                {"/ImportData", "PDF_IMPORT_DATA", "MALICIOUS", "PDF imports outside data"},
                {"/EmbeddedFile", "PDF_EMBEDDED_FILE", "SUSPICIOUS", "Hidden file attached inside PDF"},
                {"/RichMedia", "PDF_MULTIMEDIA", "SUSPICIOUS", "Multimedia / Flash content in PDF"},
                {"/XFA", "PDF_XFA_FORM", "SUSPICIOUS", "Dynamic XFA form in PDF"}};
        for (String[] k : keys) {
            if (report.has(k[1])) continue;
            byte[] needle = k[0].getBytes(StandardCharsets.ISO_8859_1);
            int from = 0;
            int at;
            while ((at = indexOf(text, needle, from, text.length)) >= 0) {
                int next = at + needle.length < text.length ? text[at + needle.length] & 0xFF : ' ';
                boolean delimiter = next == ' ' || next == '(' || next == '<' || next == '/' || next == '['
                        || next == '\r' || next == '\n' || next == '\t' || next == '>' || next == 's';
                if (delimiter) {
                    report.add(UploadFinding.block(ThreatLevel.valueOf(k[2]), k[1], k[3],
                            "Keyword '" + k[0] + "' at byte " + at + " of the raw PDF (in an object the reader may "
                                    + "still use, e.g. an older revision or unreferenced object).",
                            excerpt(b, Math.max(0, at - 30), 120)));
                    break;
                }
                from = at + 1;
            }
        }
    }

    /** Copy of the raw PDF with stream bodies blanked, so only structure/strings are text-scanned. */
    private static byte[] blankStreamContents(byte[] b) {
        byte[] copy = b.clone();
        byte[] start = "stream".getBytes(StandardCharsets.ISO_8859_1);
        byte[] end = "endstream".getBytes(StandardCharsets.ISO_8859_1);
        int i = 0;
        while ((i = indexOf(copy, start, i, copy.length)) >= 0) {
            if (i >= 3 && copy[i - 1] == 'd' && copy[i - 2] == 'n' && copy[i - 3] == 'e') { i += start.length; continue; }
            int bodyStart = i + start.length;
            int bodyEnd = indexOf(copy, end, bodyStart, copy.length);
            if (bodyEnd < 0) break;
            java.util.Arrays.fill(copy, bodyStart, bodyEnd, (byte) ' ');
            i = bodyEnd + end.length;
        }
        return copy;
    }

    // ================================================================ helpers

    private static String nameOf(COSBase base) {
        if (base instanceof COSName n) return n.getName();
        if (base instanceof COSArray a && a.size() > 0 && a.getObject(0) instanceof COSName n) return n.getName();
        return null;
    }

    private static String textOf(COSBase base) {
        try {
            if (base instanceof COSString s) return s.getString();
            if (base instanceof COSStream st) {
                try (InputStream in = st.createInputStream()) {
                    return new String(in.readNBytes(400), StandardCharsets.ISO_8859_1);
                }
            }
            if (base instanceof COSName n) return n.getName();
        } catch (IOException | RuntimeException ignored) {
            // evidence only
        }
        return "";
    }

    private static String fileSpecName(COSBase spec) {
        if (spec instanceof COSString s) return s.getString();
        if (spec instanceof COSDictionary d) {
            for (String k : new String[]{"UF", "F", "DOS", "Unix", "Mac"}) {
                String v = textOf(d.getDictionaryObject(COSName.getPDFName(k)));
                if (!v.isBlank()) return v;
            }
        }
        return "(unnamed)";
    }

    private static String firstNonNull(String... values) {
        for (String v : values) if (v != null) return v;
        return "";
    }

    /**
     * Samsung SEF trailer: ... "SEFH" directory, then a 4-byte little-endian
     * directory length, then "SEFT". Anything else ending in "SEFT" is fake.
     */
    private static boolean validSamsungTrailer(byte[] b, int trailerStart) {
        int n = b.length;
        long dirLen = u(b, n - 8) | (u(b, n - 7) << 8) | (u(b, n - 6) << 16) | ((long) u(b, n - 5) << 24);
        long dirStart = n - 8 - dirLen;
        return dirLen >= 8 && dirStart >= trailerStart && startsWith(b, (int) dirStart, "SEFH");
    }

    private static boolean isIsoBmff(byte[] t) {
        int i = 0;
        int boxes = 0;
        while (i + 8 <= t.length && boxes < 10_000) {
            long size = ((long) u(t, i) << 24) | (u(t, i + 1) << 16) | (u(t, i + 2) << 8) | u(t, i + 3);
            if (size == 1 && i + 16 <= t.length) {
                size = 0;
                for (int k = 0; k < 8; k++) size = (size << 8) | u(t, i + 8 + k);
            } else if (size == 0) {
                return true; // box extends to end
            }
            if (size < 8 || i + size > t.length) return false;
            i += (int) size;
            boxes++;
        }
        return i == t.length;
    }

    private static boolean containsAscii(byte[] b, int from, int to, String... words) {
        for (String w : words) if (indexOf(b, w.getBytes(StandardCharsets.ISO_8859_1), from, to) >= 0) return true;
        return false;
    }

    private static boolean looksLikeText(byte[] b) {
        int n = Math.min(b.length, 4096);
        if (n == 0) return false;
        int printable = 0;
        for (int i = 0; i < n; i++) {
            int c = u(b, i);
            if (c == 0) return false;
            if (c >= 0x20 || c == '\n' || c == '\r' || c == '\t' || c >= 0x80) printable++;
        }
        return printable >= n * 0.95;
    }

    private static String textHead(byte[] b, int max) {
        int start = (b.length >= 3 && u(b, 0) == 0xEF && u(b, 1) == 0xBB && u(b, 2) == 0xBF) ? 3 : 0;
        return new String(b, start, Math.max(0, Math.min(b.length, max) - start), StandardCharsets.ISO_8859_1);
    }

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Printable, single-line excerpt (non-printable bytes shown as '.'), never executed. */
    static String excerpt(byte[] b, int from, int len) {
        if (b == null || from < 0 || from >= b.length) return "";
        int to = Math.min(b.length, from + len);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            int c = u(b, i);
            sb.append(c >= 0x20 && c < 0x7F ? (char) c : (c == '\n' || c == '\r' ? ' ' : '.'));
        }
        return sb.toString();
    }

    static String excerpt(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < MAX_EVIDENCE; i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7F) sb.append(String.format("\\x%02X", (int) c));
            else if (c > 0x7E) sb.append(String.format("\\u%04X", (int) c));
            else sb.append(c);
        }
        return sb.toString();
    }

    private static int u(byte[] b, int i) {
        return i >= 0 && i < b.length ? b[i] & 0xFF : -1;
    }

    private static boolean startsWith(byte[] b, int at, String s) {
        if (at < 0 || at + s.length() > b.length) return false;
        for (int i = 0; i < s.length(); i++) if ((b[at + i] & 0xFF) != (s.charAt(i) & 0xFF)) return false;
        return true;
    }

    static int indexOf(byte[] b, byte[] needle, int from, int to) {
        int last = Math.min(to, b.length) - needle.length;
        outer:
        for (int i = Math.max(0, from); i <= last; i++) {
            if (b[i] != needle[0]) continue;
            for (int k = 1; k < needle.length; k++) if (b[i + k] != needle[k]) continue outer;
            return i;
        }
        return -1;
    }

    private static int lastIndexOf(byte[] b, byte[] needle, int notBefore) {
        outer:
        for (int i = b.length - needle.length; i >= Math.max(0, notBefore); i--) {
            for (int k = 0; k < needle.length; k++) if (b[i + k] != needle[k]) continue outer;
            return i;
        }
        return -1;
    }
}
