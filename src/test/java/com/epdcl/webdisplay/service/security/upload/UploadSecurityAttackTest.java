package com.epdcl.webdisplay.service.security.upload;

import com.epdcl.webdisplay.service.security.DocumentSecurityService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Runs every file in security-tests/upload-attack-samples through the real
 * upload security pipeline and checks it is blocked or accepted as expected.
 * A tiny fake ClamAV is started so the test needs no antivirus installed
 * (it reports the standard EICAR test file as infected, like real ClamAV).
 */
class UploadSecurityAttackTest {

    private static ServerSocket fakeClamAv;
    private static final List<String> rejected = new ArrayList<>();

    private static final UploadIncidentSink SINK = new UploadIncidentSink() {
        @Override public void checkAllowed(String purpose) { }
        @Override public boolean recordRejection(String reference, UploadInspectionReport report, byte[] original, String purpose) {
            rejected.add(reference);
            return true;
        }
        @Override public void recordAccepted(UploadInspectionReport report, String purpose) { }
    };

    @BeforeAll
    static void startFakeClamAv() throws Exception {
        fakeClamAv = new ServerSocket(0);
        Thread t = new Thread(() -> {
            while (!fakeClamAv.isClosed()) {
                try (Socket c = fakeClamAv.accept()) {
                    DataInputStream in = new DataInputStream(c.getInputStream());
                    in.readNBytes(10);
                    ByteArrayOutputStream all = new ByteArrayOutputStream();
                    while (true) {
                        int n = in.readInt();
                        if (n == 0) break;
                        all.write(in.readNBytes(n));
                    }
                    boolean eicar = all.toString(StandardCharsets.ISO_8859_1).contains("EICAR-STANDARD-ANTIVIRUS-TEST-FILE");
                    c.getOutputStream().write((eicar ? "stream: Eicar-Test-Signature FOUND\0" : "stream: OK\0")
                            .getBytes(StandardCharsets.US_ASCII));
                } catch (Exception ignored) {
                    // socket closed at the end of the tests
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    @AfterAll
    static void stopFakeClamAv() throws Exception {
        fakeClamAv.close();
    }

    private static DocumentSecurityService service() {
        return new DocumentSecurityService(new ClamAvClient("127.0.0.1", fakeClamAv.getLocalPort(), 5000), SINK);
    }

    @TestFactory
    List<DynamicTest> everySampleIsBlockedOrAcceptedAsExpected() throws Exception {
        Path dir = Path.of("security-tests", "upload-attack-samples");
        assumeTrue(Files.isRegularFile(dir.resolve("manifest.tsv")), "sample kit not present");
        DocumentSecurityService service = service();
        List<DynamicTest> tests = new ArrayList<>();
        for (String line : Files.readAllLines(dir.resolve("manifest.tsv"), StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] f = line.split("\t");
            tests.add(DynamicTest.dynamicTest(f[0] + " - " + f[4], () -> {
                byte[] bytes = Files.readAllBytes(dir.resolve(f[0]));
                DocumentSecurityService.Outcome outcome = service.evaluate(bytes, f[1], f[2]);
                String got = outcome.isAccepted() ? "ACCEPT" : "BLOCK";
                String why = outcome.report() == null ? "" : outcome.report().findings().stream()
                        .map(x -> x.code() + ": " + x.detail()).collect(Collectors.joining(" | "));
                assertEquals(f[3], got, f[4] + " -> " + why);
                if (!outcome.isAccepted()) {
                    assertTrue(outcome.message().contains("Reference: UPL-") || outcome.message().contains("(Reference: UPL-"),
                            "user message must carry a reference: " + outcome.message());
                }
            }));
        }
        return tests;
    }

    @Test
    void attackMessagesDoNotRevealWhichCheckFired() {
        DocumentSecurityService.Outcome o = service().evaluate(
                "#!/bin/sh\necho test\n".getBytes(StandardCharsets.UTF_8), "Aadhaar.pdf", "application/pdf");
        assertFalse(o.isAccepted());
        assertEquals(ThreatLevel.MALICIOUS, o.report().verdict());
        assertFalse(o.message().toLowerCase().contains("shell"), o.message());
        assertTrue(o.report().has("DISGUISED_FILE"));
    }

    @Test
    void quarantineStoresEncryptedSampleThatDecryptsBack(@TempDir Path tmp) throws Exception {
        UploadQuarantine q = new UploadQuarantine(tmp.resolve("q"), "", 10_000_000);
        byte[] payload = "#!/bin/sh\necho test\n".getBytes(StandardCharsets.UTF_8);
        String ref = "UPL-20261125-101530-ABCDEF";
        assertTrue(q.storeSample(ref, payload).startsWith("STORED"));
        byte[] stored = Files.readAllBytes(tmp.resolve("q").resolve(ref + ".sample.enc"));
        assertFalse(new String(stored, StandardCharsets.ISO_8859_1).contains("#!/bin/sh"), "sample must be encrypted");
        Path out = tmp.resolve("plain.bin");
        QuarantineTool.main(new String[]{tmp.resolve("q").toString(), ref, out.toString()});
        assertArrayEquals(payload, Files.readAllBytes(out));
        assertTrue(q.report("../../etc/passwd").isEmpty());
    }

    @Test
    void reportJsonNeutralisesHostileFileNames() {
        UploadInspectionReport r = new UploadInspector().inspect(
                new byte[]{1, 2, 3}, "<img src=x onerror=alert(1)>‮gpj.sh", "image/jpeg");
        String json = IncidentJson.build("UPL-20261125-101530-ABCDEF", r, "test", new java.util.LinkedHashMap<>(), "n/a");
        assertFalse(json.contains("<img"), json);
        assertFalse(json.contains("‮"), json);
        assertTrue(r.has("FILENAME_INJECTION") && r.has("FILENAME_UNICODE_SPOOFING"));
    }

    @Test
    void cleanJpegWithTrailingPaddingIsAccepted() throws Exception {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(40, 30, java.awt.image.BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "jpg", o);
        byte[] padded = Arrays.copyOf(o.toByteArray(), o.size() + 4096);
        assertTrue(service().evaluate(padded, "photo.jpg", "image/jpeg").isAccepted());
    }

    // ------------------------------------------------------------------
    // Issue 1: PDF content that cannot be fully decoded must be refused
    // ------------------------------------------------------------------

    /** Builds a one-page PDF whose page content is the given stream (dictionary entries + raw bytes). */
    private static byte[] pdfWithContentStream(String streamDict, byte[] streamData) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        List<Integer> offsets = new ArrayList<>();
        java.util.function.Consumer<String> w = t -> out.writeBytes(t.getBytes(StandardCharsets.ISO_8859_1));
        w.accept("%PDF-1.7\n");
        offsets.add(out.size());
        w.accept("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        offsets.add(out.size());
        w.accept("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        offsets.add(out.size());
        w.accept("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R >>\nendobj\n");
        offsets.add(out.size());
        w.accept("4 0 obj\n<< " + streamDict + " /Length " + streamData.length + " >>\nstream\n");
        out.writeBytes(streamData);
        w.accept("\nendstream\nendobj\n");
        int xref = out.size();
        StringBuilder x = new StringBuilder("xref\n0 5\n0000000000 65535 f \n");
        for (int off : offsets) x.append(String.format("%010d 00000 n \n", off));
        x.append("trailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        w.accept(x.toString());
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] data) {
        java.util.zip.Deflater d = new java.util.zip.Deflater();
        d.setInput(data);
        d.finish();
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        while (!d.finished()) o.write(buf, 0, d.deflate(buf));
        d.end();
        return o.toByteArray();
    }

    @Test
    void pdfStreamWithUnsupportedFilterIsRefused() {
        byte[] pdf = pdfWithContentStream("/Filter /NotARealFilter", "BT /F1 12 Tf (hello) Tj ET".getBytes(StandardCharsets.US_ASCII));
        DocumentSecurityService.Outcome o = service().evaluate(pdf, "Bill.pdf", "application/pdf");
        assertFalse(o.isAccepted(), "undecodable stream must not be accepted");
        assertTrue(o.report().has("PDF_STREAM_NOT_INSPECTABLE"), String.valueOf(o.findings()));
    }

    @Test
    void truncatedFlateStreamIsRefusedEvenThoughPdfBoxDecodesItSilently() throws Exception {
        byte[] text = ("BT /F1 12 Tf (benign text) Tj ET\n" + "x".repeat(5000)).getBytes(StandardCharsets.US_ASCII);
        byte[] compressed = deflate(text);
        byte[] cut = Arrays.copyOf(compressed, compressed.length / 2); // decoder stops early, no error from PDFBox
        byte[] pdf = pdfWithContentStream("/Filter /FlateDecode", cut);

        // Prove the premise: PDFBox itself reads this stream without any error.
        try (org.apache.pdfbox.pdmodel.PDDocument d = org.apache.pdfbox.Loader.loadPDF(pdf);
             java.io.InputStream in = d.getPage(0).getContents()) {
            in.readAllBytes();
        }
        DocumentSecurityService.Outcome o = service().evaluate(pdf, "Bill.pdf", "application/pdf");
        assertFalse(o.isAccepted());
        assertTrue(o.report().has("PDF_STREAM_NOT_INSPECTABLE"), String.valueOf(o.findings()));
    }

    @Test
    void flateStreamWithDataHiddenAfterItIsRefused() {
        byte[] good = deflate("BT /F1 12 Tf (benign text) Tj ET".getBytes(StandardCharsets.US_ASCII));
        byte[] hidden = "\nHIDDEN-PAYLOAD-AFTER-THE-COMPRESSED-DATA-0123456789".getBytes(StandardCharsets.US_ASCII);
        byte[] data = Arrays.copyOf(good, good.length + hidden.length);
        System.arraycopy(hidden, 0, data, good.length, hidden.length);
        DocumentSecurityService.Outcome o = service().evaluate(
                pdfWithContentStream("/Filter /FlateDecode", data), "Bill.pdf", "application/pdf");
        assertFalse(o.isAccepted());
        assertTrue(o.report().has("PDF_STREAM_NOT_INSPECTABLE"), String.valueOf(o.findings()));
    }

    @Test
    void validCompressedPdfStreamIsStillAccepted() {
        byte[] pdf = pdfWithContentStream("/Filter /FlateDecode",
                deflate("BT /Helvetica 12 Tf 72 720 Td (Account statement) Tj ET".getBytes(StandardCharsets.US_ASCII)));
        DocumentSecurityService.Outcome o = service().evaluate(pdf, "Statement.pdf", "application/pdf");
        assertTrue(o.isAccepted(), String.valueOf(o.findings()));
    }

    @Test
    void jpegInsidePdfWithDataAfterItsEndIsRefused() throws Exception {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(40, 30, java.awt.image.BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream jpg = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "jpg", jpg);
        jpg.writeBytes("#!/bin/sh\necho hidden-in-pdf-image\n".getBytes(StandardCharsets.US_ASCII));
        byte[] pdf;
        try (org.apache.pdfbox.pdmodel.PDDocument d = new org.apache.pdfbox.pdmodel.PDDocument()) {
            org.apache.pdfbox.pdmodel.PDPage page = new org.apache.pdfbox.pdmodel.PDPage();
            d.addPage(page);
            org.apache.pdfbox.cos.COSStream s = d.getDocument().createCOSStream();
            s.setItem(org.apache.pdfbox.cos.COSName.TYPE, org.apache.pdfbox.cos.COSName.XOBJECT);
            s.setItem(org.apache.pdfbox.cos.COSName.SUBTYPE, org.apache.pdfbox.cos.COSName.IMAGE);
            s.setInt(org.apache.pdfbox.cos.COSName.WIDTH, 40);
            s.setInt(org.apache.pdfbox.cos.COSName.HEIGHT, 30);
            s.setInt(org.apache.pdfbox.cos.COSName.BITS_PER_COMPONENT, 8);
            s.setItem(org.apache.pdfbox.cos.COSName.COLORSPACE, org.apache.pdfbox.cos.COSName.DEVICERGB);
            try (java.io.OutputStream os = s.createRawOutputStream()) { os.write(jpg.toByteArray()); }
            s.setItem(org.apache.pdfbox.cos.COSName.FILTER, org.apache.pdfbox.cos.COSName.DCT_DECODE);
            org.apache.pdfbox.cos.COSDictionary xobjects = new org.apache.pdfbox.cos.COSDictionary();
            xobjects.setItem("Im1", s);
            org.apache.pdfbox.cos.COSDictionary resources = new org.apache.pdfbox.cos.COSDictionary();
            resources.setItem(org.apache.pdfbox.cos.COSName.XOBJECT, xobjects);
            page.getCOSObject().setItem(org.apache.pdfbox.cos.COSName.RESOURCES, resources);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            d.save(o, org.apache.pdfbox.pdfwriter.compress.CompressParameters.NO_COMPRESSION);
            pdf = o.toByteArray();
        }
        DocumentSecurityService.Outcome o = service().evaluate(pdf, "Photo_ID.pdf", "application/pdf");
        assertFalse(o.isAccepted());
        assertTrue(o.report().has("HIDDEN_DATA_AFTER_END"), String.valueOf(o.findings()));
    }

    // ------------------------------------------------------------------
    // Issue 2: attachments are antivirus-scanned in full, never truncated
    // ------------------------------------------------------------------

    @Test
    void malwarePastTheFirstFiveMegabytesOfAnAttachmentIsDetected() throws Exception {
        String eicar = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*";
        byte[] attachment = new byte[6 * 1024 * 1024 + eicar.length()];
        Arrays.fill(attachment, (byte) 'A');
        System.arraycopy(eicar.getBytes(StandardCharsets.US_ASCII), 0, attachment, 6 * 1024 * 1024, eicar.length());
        byte[] pdf;
        try (org.apache.pdfbox.pdmodel.PDDocument d = new org.apache.pdfbox.pdmodel.PDDocument()) {
            d.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            var spec = new org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification();
            spec.setFile("data.txt");
            spec.setEmbeddedFile(new org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile(
                    d, new java.io.ByteArrayInputStream(attachment), org.apache.pdfbox.cos.COSName.FLATE_DECODE));
            var tree = new org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode();
            tree.setNames(java.util.Map.of("data.txt", spec));
            var names = new org.apache.pdfbox.pdmodel.PDDocumentNameDictionary(d.getDocumentCatalog());
            names.setEmbeddedFiles(tree);
            d.getDocumentCatalog().setNames(names);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            d.save(o);
            pdf = o.toByteArray();
        }
        assertTrue(pdf.length < UploadInspector.MAX_BYTES, "test PDF must be under the upload limit");

        DocumentSecurityService.Outcome o = service().evaluate(pdf, "Statement.pdf", "application/pdf");
        assertFalse(o.isAccepted());
        assertEquals(attachment.length, o.report().embeddedFiles().get(0).bytes().length, "attachment must be kept whole");
        assertTrue(o.report().has("MALWARE_IN_ATTACHMENT"), "antivirus must see the end of the attachment: " + o.findings());
    }

    // ------------------------------------------------------------------
    // Issue 3: the uploader is told "recorded" only when it really was
    // ------------------------------------------------------------------

    @Test
    void messageDoesNotClaimRecordingWhenRecordingFailed() {
        UploadIncidentSink failing = new UploadIncidentSink() {
            @Override public void checkAllowed(String purpose) { }
            @Override public boolean recordRejection(String r, UploadInspectionReport rep, byte[] o, String p) { return false; }
            @Override public void recordAccepted(UploadInspectionReport rep, String p) { }
        };
        UploadIncidentSink throwing = new UploadIncidentSink() {
            @Override public void checkAllowed(String purpose) { }
            @Override public boolean recordRejection(String r, UploadInspectionReport rep, byte[] o, String p) {
                throw new IllegalStateException("database down");
            }
            @Override public void recordAccepted(UploadInspectionReport rep, String p) { }
        };
        byte[] script = "#!/bin/sh\necho test\n".getBytes(StandardCharsets.UTF_8);
        ClamAvClient clam = new ClamAvClient("127.0.0.1", fakeClamAv.getLocalPort(), 5000);

        DocumentSecurityService.Outcome ok = service().evaluate(script, "Aadhaar.pdf", "application/pdf");
        assertTrue(ok.message().contains("has been recorded"), ok.message());

        for (UploadIncidentSink sink : List.of(failing, throwing)) {
            DocumentSecurityService.Outcome o = new DocumentSecurityService(clam, sink)
                    .evaluate(script, "Aadhaar.pdf", "application/pdf");
            assertFalse(o.isAccepted(), "a recording failure must never accept the file");
            assertFalse(o.message().contains("recorded"), o.message());
            assertTrue(o.message().contains("Reference: UPL-"), o.message());
        }
    }

    // ------------------------------------------------------------------
    // Review round 3: no tolerance for bytes after a compressed stream,
    // and every layer of a filter chain is verified
    // ------------------------------------------------------------------

    private static final byte[] PAGE_TEXT =
            "BT /Helvetica 12 Tf 72 720 Td (Account statement) Tj ET".getBytes(StandardCharsets.US_ASCII);

    /** Encodes with PDFBox's own encoder, i.e. exactly what a real PDF writer produces. */
    private static byte[] encode(String filter, byte[] data) throws java.io.IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        org.apache.pdfbox.filter.FilterFactory.INSTANCE
                .getFilter(org.apache.pdfbox.cos.COSName.getPDFName(filter))
                .encode(new java.io.ByteArrayInputStream(data), o, new org.apache.pdfbox.cos.COSDictionary(), 0);
        return o.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.writeBytes(p);
        return o.toByteArray();
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    /** PDFBox itself reads the page content without any error (the premise of the hidden-data tests). */
    private static void pdfBoxReadsItWithoutError(byte[] pdf) throws Exception {
        try (org.apache.pdfbox.pdmodel.PDDocument d = org.apache.pdfbox.Loader.loadPDF(pdf);
             java.io.InputStream in = d.getPage(0).getContents()) {
            in.readAllBytes();
        }
    }

    private static void assertRefusedAsNotInspectable(byte[] pdf, String why) {
        DocumentSecurityService.Outcome o = service().evaluate(pdf, "Bill.pdf", "application/pdf");
        assertFalse(o.isAccepted(), why + " must not be accepted");
        assertTrue(o.report().has("PDF_STREAM_NOT_INSPECTABLE"), why + ": " + o.findings());
    }

    private static void assertAccepted(byte[] pdf, String what) {
        DocumentSecurityService.Outcome o = service().evaluate(pdf, "Statement.pdf", "application/pdf");
        assertTrue(o.isAccepted(), what + " must be accepted: " + o.findings());
    }

    @Test
    void shortPayloadsAfterAValidFlateStreamAreRefused() throws Exception {
        // The previous version tolerated up to 16 such bytes. Every length from 1 to 16 is refused now.
        byte[] good = deflate(PAGE_TEXT);
        String payload = "PAYLOAD-87654321";                // 16 bytes
        for (int n = 1; n <= payload.length(); n++) {
            byte[] pdf = pdfWithContentStream("/Filter /FlateDecode", concat(good, ascii(payload.substring(0, n))));
            pdfBoxReadsItWithoutError(pdf);
            assertRefusedAsNotInspectable(pdf, n + " hidden byte(s) after the compressed data");
        }
        // Hidden bytes surrounded by padding are still found.
        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter /FlateDecode",
                concat(good, ascii("\r\n\0\0  X\n"))), "one byte between padding");
    }

    @Test
    void onlyRealPaddingIsAllowedAfterAFlateStream() {
        byte[] good = deflate(PAGE_TEXT);
        assertAccepted(pdfWithContentStream("/Filter /FlateDecode", concat(good, ascii("\r\n \t\f\0\0"))),
                "Flate stream followed only by whitespace/NUL padding");
    }

    @Test
    void emptyCompressedStreamIsAccepted() throws Exception {
        // PDF writers emit these for blank pages; nothing can be hidden in them.
        assertAccepted(pdfWithContentStream("/Filter /FlateDecode", encode("FlateDecode", new byte[0])),
                "empty Flate stream");
        assertAccepted(pdfWithContentStream("/Filter /FlateDecode", new byte[0]), "zero-length Flate stream");
    }

    @Test
    void validFilterChainsAreAccepted() throws Exception {
        byte[] flate = encode("FlateDecode", PAGE_TEXT);
        assertAccepted(pdfWithContentStream("/Filter [/ASCII85Decode /FlateDecode]", encode("ASCII85Decode", flate)),
                "[/ASCII85Decode /FlateDecode]");
        assertAccepted(pdfWithContentStream("/Filter [/A85 /Fl]", encode("ASCII85Decode", flate)),
                "[/A85 /Fl] (abbreviated names)");
        assertAccepted(pdfWithContentStream("/Filter [/ASCIIHexDecode /FlateDecode]", encode("ASCIIHexDecode", flate)),
                "[/ASCIIHexDecode /FlateDecode]");
        assertAccepted(pdfWithContentStream("/Filter [/ASCII85Decode /LZWDecode]",
                encode("ASCII85Decode", encode("LZWDecode", PAGE_TEXT))), "[/ASCII85Decode /LZWDecode]");
        assertAccepted(pdfWithContentStream("/Filter [/ASCIIHexDecode /RunLengthDecode]",
                encode("ASCIIHexDecode", encode("RunLengthDecode", PAGE_TEXT))), "[/ASCIIHexDecode /RunLengthDecode]");
        assertAccepted(pdfWithContentStream("/Filter /LZWDecode", encode("LZWDecode", PAGE_TEXT)), "LZWDecode alone");
    }

    @Test
    void flateThatIsNotTheFirstFilterIsStillVerified() throws Exception {
        byte[] flate = encode("FlateDecode", concat(PAGE_TEXT, ascii(" " + "x".repeat(4000))));

        // Data hidden after the INNER Flate layer (the previous version only checked a first-position Flate).
        byte[] hidden = encode("ASCII85Decode", concat(flate, ascii("PAYLOAD-87654321")));
        byte[] pdf = pdfWithContentStream("/Filter [/ASCII85Decode /FlateDecode]", hidden);
        pdfBoxReadsItWithoutError(pdf);
        assertRefusedAsNotInspectable(pdf, "data hidden after an inner Flate layer");

        // Truncated INNER Flate layer: PDFBox returns partial data without an error.
        byte[] truncated = encode("ASCII85Decode", Arrays.copyOf(flate, flate.length / 2));
        pdf = pdfWithContentStream("/Filter [/ASCII85Decode /FlateDecode]", truncated);
        pdfBoxReadsItWithoutError(pdf);
        assertRefusedAsNotInspectable(pdf, "truncated inner Flate layer");

        // Same with the other text encoding in front.
        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter [/ASCIIHexDecode /FlateDecode]",
                encode("ASCIIHexDecode", concat(flate, ascii("X")))), "one byte hidden after Flate under ASCIIHex");
    }

    @Test
    void dataAfterAnOuterLayerEndMarkerIsRefused() throws Exception {
        byte[] flate = encode("FlateDecode", PAGE_TEXT);
        byte[] a85 = encode("ASCII85Decode", flate);                  // ends with "~>"
        byte[] pdf = pdfWithContentStream("/Filter [/ASCII85Decode /FlateDecode]", concat(a85, ascii("\nPAYLOAD")));
        pdfBoxReadsItWithoutError(pdf);
        assertRefusedAsNotInspectable(pdf, "data after the ASCII85 '~>' end marker");

        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter [/ASCIIHexDecode /FlateDecode]",
                concat(encode("ASCIIHexDecode", flate), ascii(">PAYLOAD"))), "data after the ASCIIHex '>' end marker");
        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter [/ASCII85Decode /FlateDecode]",
                Arrays.copyOf(a85, a85.length - 2)), "ASCII85 layer without its '~>' end marker (cut off)");
    }

    @Test
    void lzwAndRunLengthLayersMustEndAtTheirEndMarker() throws Exception {
        byte[] lzw = encode("LZWDecode", concat(PAGE_TEXT, ascii(" " + "abcab".repeat(500))));
        byte[] pdf = pdfWithContentStream("/Filter [/ASCII85Decode /LZWDecode]",
                encode("ASCII85Decode", concat(lzw, ascii("PAYLOAD"))));
        pdfBoxReadsItWithoutError(pdf);
        assertRefusedAsNotInspectable(pdf, "data after the LZW end-of-data code");
        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter /LZWDecode",
                Arrays.copyOf(lzw, lzw.length - 4)), "LZW data cut off before its end-of-data code");

        byte[] rl = encode("RunLengthDecode", PAGE_TEXT);
        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter /RunLengthDecode", concat(rl, ascii("PAYLOAD"))),
                "data after the RunLength end-of-data marker");
        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter /RunLengthDecode",
                Arrays.copyOf(rl, rl.length - 1)), "RunLength data without its end-of-data marker");
    }

    @Test
    void chainsThatCannotBeVerifiedAreRefused() throws Exception {
        byte[] flate = encode("FlateDecode", PAGE_TEXT);
        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter [/ASCII85Decode /NotARealFilter]",
                encode("ASCII85Decode", flate)), "chain with an unsupported filter");
        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter [/FlateDecode /DCTDecode]", flate),
                "JPEG layer in a non-image stream");
        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter [/ASCII85Decode 5]", encode("ASCII85Decode", flate)),
                "filter list containing a non-name");

        // More layers than any real PDF uses.
        byte[] data = PAGE_TEXT;
        StringBuilder chain = new StringBuilder();
        for (int i = 0; i <= PdfStreamLayers.MAX_LAYERS; i++) {
            data = encode("ASCIIHexDecode", data);
            chain.append(" /ASCIIHexDecode");
        }
        assertRefusedAsNotInspectable(pdfWithContentStream("/Filter [" + chain + " ]", data), "too many layers");
    }

    /** One-page PDF that draws one image XObject (dictionary entries + raw bytes). */
    private static byte[] pdfWithImageStream(String imageDict, byte[] imageData) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> offsets = new ArrayList<>();
        java.util.function.Consumer<String> w = t -> out.writeBytes(t.getBytes(StandardCharsets.ISO_8859_1));
        String content = "q 40 0 0 30 72 700 cm /Im1 Do Q";
        w.accept("%PDF-1.7\n");
        offsets.add(out.size());
        w.accept("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        offsets.add(out.size());
        w.accept("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");
        offsets.add(out.size());
        w.accept("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R"
                + " /Resources << /XObject << /Im1 5 0 R >> >> >>\nendobj\n");
        offsets.add(out.size());
        w.accept("4 0 obj\n<< /Length " + content.length() + " >>\nstream\n" + content + "\nendstream\nendobj\n");
        offsets.add(out.size());
        w.accept("5 0 obj\n<< /Type /XObject /Subtype /Image /Width 40 /Height 30 /BitsPerComponent 8"
                + " /ColorSpace /DeviceRGB " + imageDict + " /Length " + imageData.length + " >>\nstream\n");
        out.writeBytes(imageData);
        w.accept("\nendstream\nendobj\n");
        int xref = out.size();
        StringBuilder x = new StringBuilder("xref\n0 6\n0000000000 65535 f \n");
        for (int off : offsets) x.append(String.format("%010d 00000 n \n", off));
        x.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        w.accept(x.toString());
        return out.toByteArray();
    }

    @Test
    void imageFilterChainsAreVerifiedToo() throws Exception {
        byte[] pixels = new byte[40 * 30 * 3];
        for (int i = 0; i < pixels.length; i++) pixels[i] = (byte) (i * 7);
        byte[] flate = encode("FlateDecode", pixels);
        assertAccepted(pdfWithImageStream("/Filter /FlateDecode", flate), "Flate image");
        assertAccepted(pdfWithImageStream("/Filter [/ASCII85Decode /FlateDecode]", encode("ASCII85Decode", flate)),
                "[/ASCII85Decode /FlateDecode] image");
        assertRefusedAsNotInspectable(pdfWithImageStream("/Filter /FlateDecode", concat(flate, ascii("PAYLOAD"))),
                "data hidden after Flate image data");
        assertRefusedAsNotInspectable(pdfWithImageStream("/Filter [/ASCII85Decode /FlateDecode]",
                encode("ASCII85Decode", concat(flate, ascii("PAYLOAD")))), "data hidden after an inner Flate image layer");

        // A JPEG behind another layer is now walked as well (previously only a lone /DCTDecode was).
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(40, 30, java.awt.image.BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream jpg = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "jpg", jpg);
        assertAccepted(pdfWithImageStream("/Filter [/ASCIIHexDecode /DCTDecode]", encode("ASCIIHexDecode", jpg.toByteArray())),
                "[/ASCIIHexDecode /DCTDecode] image");
        byte[] jpgWithScript = concat(jpg.toByteArray(), ascii("#!/bin/sh\necho hidden-in-pdf-image\n"));
        DocumentSecurityService.Outcome o = service().evaluate(
                pdfWithImageStream("/Filter [/ASCIIHexDecode /DCTDecode]", encode("ASCIIHexDecode", jpgWithScript)),
                "Bill.pdf", "application/pdf");
        assertFalse(o.isAccepted(), "script after the end of a JPEG behind /ASCIIHexDecode: " + o.findings());
    }

    @Test
    void ownerPasswordEncryptedPdfIsStillAccepted() throws Exception {
        // Banks' own statements are often "owner-password" protected (opens without a password).
        byte[] pdf;
        try (org.apache.pdfbox.pdmodel.PDDocument d = new org.apache.pdfbox.pdmodel.PDDocument()) {
            org.apache.pdfbox.pdmodel.PDPage page = new org.apache.pdfbox.pdmodel.PDPage();
            d.addPage(page);
            try (org.apache.pdfbox.pdmodel.PDPageContentStream cs = new org.apache.pdfbox.pdmodel.PDPageContentStream(d, page)) {
                cs.beginText();
                cs.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(72, 720);
                cs.showText("Account statement");
                cs.endText();
            }
            org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy policy =
                    new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy(
                            "owner-secret", "", new org.apache.pdfbox.pdmodel.encryption.AccessPermission());
            policy.setEncryptionKeyLength(256);
            d.protect(policy);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            d.save(o);
            pdf = o.toByteArray();
        }
        assertAccepted(pdf, "owner-password (AES-256) encrypted statement");
    }
}
