package com.epdcl.webdisplay.service.security;

import com.epdcl.webdisplay.service.security.upload.ClamAvClient;
import com.epdcl.webdisplay.service.security.upload.ThreatLevel;
import com.epdcl.webdisplay.service.security.upload.UploadFinding;
import com.epdcl.webdisplay.service.security.upload.UploadIncidentSink;
import com.epdcl.webdisplay.service.security.upload.UploadInspectionReport;
import com.epdcl.webdisplay.service.security.upload.UploadInspector;
import com.epdcl.webdisplay.service.security.upload.UploadRejectedException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Security gate for every uploaded identity / address document.
 *
 * Order of work, identical for every file (clean or not):
 *   1. Deep inspection (UploadInspector): real file type vs name, disguised
 *      programs/scripts, hidden data, PDF active content, metadata payloads...
 *   2. Antivirus (ClamAV) on the original file and on every attachment
 *      found inside it - the exact signature name is recorded.
 *   3. Any problem -> the upload is REFUSED (never "cleaned and accepted"),
 *      and the incident is recorded with full details + the original file
 *      in encrypted quarantine. The uploader gets a reference number.
 *   4. Only a file with no problems is re-created from scratch (images
 *      re-encoded, PDF links/metadata removed), checked again, scanned again
 *      and then returned for storage.
 *
 * If the antivirus cannot give an answer the upload is refused (fail closed).
 */
@Service
public class DocumentSecurityService {

    public static final String PURPOSE_ID_DOCUMENT = "ID document (account opening)";
    public static final String PURPOSE_ID_REUPLOAD = "ID document (re-upload)";
    public static final String PURPOSE_ADDRESS_PROOF = "Address proof";
    public static final String PURPOSE_SECURITY_TEST = "Security test endpoint";

    private static final int MAX_BYTES = UploadInspector.MAX_BYTES;
    private static final int MAX_PDF_PAGES = UploadInspector.MAX_PDF_PAGES;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DateTimeFormatter REF_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final UploadInspector inspector = new UploadInspector();
    private final ClamAvClient antivirus;
    private final UploadIncidentSink incidents;

    @Autowired
    public DocumentSecurityService(
            @Value("${app.document.scan.enabled:true}") boolean scanEnabled,
            @Value("${app.document.scan.clamav-host:127.0.0.1}") String clamHost,
            @Value("${app.document.scan.clamav-port:3310}") int clamPort,
            @Value("${app.document.scan.timeout-ms:10000}") int timeoutMs,
            UploadIncidentSink incidents) {

        if (!scanEnabled) {
            throw new IllegalStateException(
                    "Document uploads cannot be enabled without mandatory antivirus scanning.");
        }
        if (clamHost == null || clamHost.isBlank() || clamPort < 1 || clamPort > 65535 || timeoutMs < 1000) {
            throw new IllegalStateException("Invalid ClamAV configuration.");
        }
        this.antivirus = new ClamAvClient(clamHost, clamPort, timeoutMs);
        this.incidents = incidents;
    }

    /** For tests: supply the scanner and incident sink directly. */
    public DocumentSecurityService(ClamAvClient antivirus, UploadIncidentSink incidents) {
        this.antivirus = antivirus;
        this.incidents = incidents;
    }

    // ================================================================ public API

    public ValidatedDocument validateAndScan(MultipartFile file) {
        return validateAndScan(file, "Document upload");
    }

    public ValidatedDocument validateAndScan(MultipartFile file, String purpose) {
        if (file == null) {
            throw new IllegalArgumentException("Please upload a document.");
        }
        final byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new IllegalArgumentException("Unable to read the uploaded document.", ex);
        }
        String name = file.getOriginalFilename();
        return process(bytes, name == null ? "" : name, file.getContentType(), purpose).accepted();
    }

    /** Base64 uploads have no file name: the type is decided from the bytes alone. */
    public ValidatedDocument validateBase64AndScan(String base64Data) {
        return process(decodeBase64(base64Data), null, null, "Base64 document upload").accepted();
    }

    /**
     * Runs the full pipeline and returns the outcome instead of throwing for a
     * refused file. Only for the staff security-test endpoint; incidents are
     * still recorded exactly as for real uploads.
     */
    public Outcome evaluate(byte[] bytes, String filename, String contentType) {
        try {
            return process(bytes, filename, contentType, PURPOSE_SECURITY_TEST);
        } catch (UploadRejectedException ex) {
            return new Outcome(null, ex.report(), ex.reference(), ex.getMessage());
        }
    }

    public Outcome evaluateBase64(String base64Data) {
        try {
            return process(decodeBase64(base64Data), null, null, PURPOSE_SECURITY_TEST);
        } catch (UploadRejectedException ex) {
            return new Outcome(null, ex.report(), ex.reference(), ex.getMessage());
        }
    }

    // ================================================================ pipeline

    private Outcome process(byte[] original, String filename, String contentType, String purpose) {
        incidents.checkAllowed(purpose);

        UploadInspectionReport report;
        try {
            report = inspector.inspect(original, filename, contentType);
        } catch (RuntimeException | StackOverflowError ex) {
            report = new UploadInspectionReport(filename, contentType, original == null ? 0 : original.length, "n/a");
            report.add(UploadFinding.block(ThreatLevel.SUSPICIOUS, "INSPECTION_CRASHED",
                    "File crashed the security inspection",
                    ex.getClass().getSimpleName() + ": " + ex.getMessage()
                            + " - crafted files that break parsers are refused.", null));
        }

        scanWithAntivirus(original, report);

        if (report.isBlocked()) {
            throw reject(report, original, purpose);
        }

        // ---- The file passed every check: store a freshly re-created copy.
        String type = switch (report.actualType()) {
            case "PDF document" -> "application/pdf";
            case "PNG image" -> "image/png";
            default -> "image/jpeg";
        };
        byte[] cleaned;
        try {
            cleaned = "application/pdf".equals(type) ? cleanPdf(original) : cleanImage(original, type);
        } catch (Exception ex) {
            report.add(UploadFinding.invalid("CLEAN_COPY_FAILED", "Document could not be safely re-created",
                    ex.getClass().getSimpleName() + ": " + ex.getMessage(),
                    "The document could not be processed safely. Please save it again and upload the new copy."));
            throw reject(report, original, purpose);
        }

        UploadInspectionReport recheck = inspector.inspect(cleaned, filename, null);
        if (recheck.isBlocked() || cleaned.length > MAX_BYTES) {
            report.add(UploadFinding.invalid("CLEAN_COPY_FAILED", "Re-created document failed the checks",
                    "Re-check findings: " + recheck.blockingFindings().stream().map(UploadFinding::code).toList(),
                    "The document could not be processed safely. Please save it again and upload the new copy."));
            throw reject(report, original, purpose);
        }
        try {
            ClamAvClient.Result result = antivirus.scan(cleaned);
            if (result.infected()) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "MALWARE_SIGNATURE",
                        "Antivirus detected malware", "ClamAV signature '" + result.signature()
                                + "' in the re-created copy.", result.signature()));
                throw reject(report, original, purpose);
            }
        } catch (ClamAvClient.ScannerUnavailableException ex) {
            throw scannerUnavailable(ex);
        }

        incidents.recordAccepted(report, purpose);
        return new Outcome(new ValidatedDocument(cleaned, type), report, null, null);
    }

    private void scanWithAntivirus(byte[] original, UploadInspectionReport report) {
        try {
            ClamAvClient.Result result = antivirus.scan(original);
            report.setAntivirusResult(result.infected() ? "INFECTED: " + result.signature() : "clean");
            if (result.infected()) {
                report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "MALWARE_SIGNATURE",
                        "Antivirus detected malware",
                        "ClamAV identified the file as '" + result.signature() + "'.", result.signature()));
            }
            for (UploadInspectionReport.EmbeddedFile file : report.embeddedFiles()) {
                ClamAvClient.Result inner = antivirus.scan(file.bytes());
                if (inner.infected()) {
                    report.setAntivirusResult("INFECTED attachment '" + file.name() + "': " + inner.signature());
                    report.add(UploadFinding.block(ThreatLevel.MALICIOUS, "MALWARE_IN_ATTACHMENT",
                            "Malware inside a PDF attachment",
                            "Attachment '" + file.name() + "' (" + file.actualType() + ") is '" + inner.signature() + "'.",
                            inner.signature()));
                }
            }
        } catch (ClamAvClient.ScannerUnavailableException ex) {
            if (report.isBlocked()) {
                // Already refused for other reasons; still record the incident.
                report.setAntivirusResult("unavailable (" + ex.getMessage() + ")");
                return;
            }
            throw scannerUnavailable(ex);
        }
    }

    private UploadRejectedException reject(UploadInspectionReport report, byte[] original, String purpose) {
        String reference = "UPL-" + LocalDateTime.now().format(REF_TIME) + "-"
                + String.format("%06X", RANDOM.nextInt(0x1000000));
        boolean recorded;
        try {
            recorded = incidents.recordRejection(reference, report, original == null ? new byte[0] : original, purpose);
        } catch (RuntimeException ex) {
            // Recording must never turn a refusal into an acceptance or hide it.
            recorded = false;
        }

        String message;
        if (report.verdict().isSecurityIncident()) {
            message = "This file was blocked by our security checks"
                    + (recorded ? " and the attempt has been recorded" : "") + ". "
                    + "If it is a genuine document, please scan or save it again as a new PDF, JPG or PNG file. "
                    + "Reference: " + reference;
        } else {
            message = report.userMessage().orElse("The document could not be accepted.")
                    + " (Reference: " + reference + ")";
        }
        return new UploadRejectedException(message, reference, report);
    }

    private static IllegalStateException scannerUnavailable(Exception cause) {
        return new IllegalStateException(
                "Document security scanning is temporarily unavailable. The upload was blocked for your "
                        + "protection. Please try again later or contact the administrator.", cause);
    }

    private static byte[] decodeBase64(String base64Data) {
        if (base64Data == null || base64Data.isBlank()) {
            throw new IllegalArgumentException("Base64 document data is required.");
        }
        String encoded = base64Data.trim();
        if (encoded.startsWith("data:")) {
            int comma = encoded.indexOf(',');
            if (comma < 0 || !encoded.substring(0, comma).toLowerCase(Locale.ROOT).endsWith(";base64")) {
                throw new IllegalArgumentException("Invalid Base64 data URL.");
            }
            encoded = encoded.substring(comma + 1);
        }
        long maxEncodedLength = 4L * ((MAX_BYTES + 2L) / 3L) + 4;
        if (encoded.length() > maxEncodedLength) {
            throw new IllegalArgumentException("File size must not exceed 5 MB.");
        }
        try {
            return Base64.getMimeDecoder().decode(encoded);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid Base64 document data.", ex);
        }
    }

    // ================================================== clean copy (accepted files)

    private static byte[] cleanImage(byte[] original, String contentType) throws IOException {
        BufferedImage image;
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(original))) {
            if (input == null) throw new IllegalArgumentException("Unable to read image.");
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IllegalArgumentException("Unsupported image.");
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                image = reader.read(0);
                if (image == null) throw new IllegalArgumentException("Unable to decode image.");
            } finally {
                reader.dispose();
            }
        }
        // JPEG cannot store transparency: flatten onto white if needed.
        if ("image/jpeg".equals(contentType) && image.getColorModel().hasAlpha()) {
            BufferedImage rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = rgb.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, image.getWidth(), image.getHeight());
            g.drawImage(image, 0, 0, null);
            g.dispose();
            image = rgb;
        }
        String format = "image/png".equals(contentType) ? "png" : "jpg";
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (!ImageIO.write(image, format, output)) throw new IllegalArgumentException("Image re-encoding unavailable.");
            return output.toByteArray();
        } finally {
            image.flush();
        }
    }

    /** Keys removed from accepted PDFs (links, metadata, any leftover interactive features). */
    private static final Set<String> STRIP_PDF_KEYS = Set.of(
            "OpenAction", "AA", "A", "JavaScript", "JS", "EmbeddedFiles", "Launch", "RichMedia", "SubmitForm",
            "ImportData", "GoToR", "URI", "AcroForm", "XFA", "Perms", "Collection", "AF", "EF", "Sound", "Movie",
            "3D", "Rendition", "Metadata", "PieceInfo");

    private static byte[] cleanPdf(byte[] original) throws IOException {
        try (PDDocument pdf = Loader.loadPDF(original); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            if (pdf.getNumberOfPages() < 1 || pdf.getNumberOfPages() > MAX_PDF_PAGES) {
                throw new IllegalArgumentException("PDF page limit exceeded.");
            }
            pdf.setAllSecurityToBeRemoved(true);
            sanitize(pdf.getDocumentCatalog().getCOSObject(), Collections.newSetFromMap(new IdentityHashMap<>()));
            for (PDPage page : pdf.getPages()) {
                page.getCOSObject().removeItem(COSName.getPDFName("Annots"));
            }
            pdf.getDocumentInformation().getCOSObject().clear();
            pdf.save(output);
            return output.toByteArray();
        }
    }

    private static void sanitize(COSBase object, Set<COSBase> visited) {
        if (object == null) return;
        if (object instanceof COSObject indirect) {
            sanitize(indirect.getObject(), visited);
            return;
        }
        if (!visited.add(object)) return;
        if (object instanceof COSDictionary dictionary) {
            for (COSName key : new ArrayList<>(dictionary.keySet())) {
                if (STRIP_PDF_KEYS.contains(key.getName())) {
                    dictionary.removeItem(key);
                } else {
                    sanitize(dictionary.getItem(key), visited);
                }
            }
        } else if (object instanceof COSArray array) {
            for (int i = 0; i < array.size(); i++) sanitize(array.get(i), visited);
        }
    }

    // ================================================================== records

    public record ValidatedDocument(byte[] bytes, String contentType) { }

    /** Result of a security evaluation; accepted() is null when refused. */
    public record Outcome(ValidatedDocument accepted, UploadInspectionReport report, String reference, String message) {
        public ValidatedDocument accepted() {
            return accepted;
        }

        public boolean isAccepted() {
            return accepted != null;
        }

        public List<UploadFinding> findings() {
            return report == null ? List.of() : report.findings();
        }
    }
}
