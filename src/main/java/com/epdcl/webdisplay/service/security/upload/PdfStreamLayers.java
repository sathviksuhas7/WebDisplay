package com.epdcl.webdisplay.service.security.upload;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Independently verifies that EVERY encoding layer of a PDF stream decodes
 * completely, whatever order the filters are in (e.g. [/ASCII85Decode /FlateDecode]).
 *
 * Why: PDFBox's decoders are lenient. On damaged or truncated data they stop
 * quietly and return what they managed to decode, and they ignore anything
 * after a layer's end marker. Such data would never be inspected, so it is
 * refused here.
 *
 * A layer is complete when it ends exactly at its end marker (or the end of
 * its data) and nothing but PDF whitespace / NUL padding follows it.
 */
final class PdfStreamLayers {

    /** Outcome: problem == null means every layer was verified. */
    record Result(String problem, boolean tooLarge, byte[] jpegData) {
        static Result ok() { return new Result(null, false, null); }
        static Result fail(String problem) { return new Result(problem, false, null); }
        static Result bomb(String problem) { return new Result(problem, true, null); }
    }

    /** Real PDFs use one or two layers; anything deeper is refused rather than trusted. */
    static final int MAX_LAYERS = 8;

    private PdfStreamLayers() { }

    /**
     * @param image           the stream is an image XObject (its last layer is pixel data)
     * @param maxRawBytes     raw data larger than this cannot be verified and is refused
     * @param maxDecodedBytes limit for every decoded layer that is kept in memory
     * @param maxPixelBytes   limit for the final pixel layer of an image; that layer
     *                        is only counted, not kept, so large photos cost no memory
     */
    static Result verify(COSStream stream, boolean image, int maxRawBytes, long maxDecodedBytes, long maxPixelBytes) {
        List<String> filters = new ArrayList<>();
        COSBase f = stream.getFilters();
        if (f instanceof COSName n) {
            filters.add(n.getName());
        } else if (f instanceof COSArray a) {
            for (int i = 0; i < a.size(); i++) {
                if (!(a.getObject(i) instanceof COSName n)) return Result.fail("has an invalid filter list");
                filters.add(n.getName());
            }
        }
        if (filters.isEmpty()) return Result.ok();
        if (filters.size() > MAX_LAYERS) {
            return Result.fail("has " + filters.size() + " encoding layers (at most " + MAX_LAYERS + " can be verified)");
        }

        byte[] data;
        try (InputStream in = stream.createRawInputStream()) {
            data = in.readNBytes(maxRawBytes + 1);
        } catch (IOException | RuntimeException ex) {
            return Result.fail("could not be read (" + ex.getClass().getSimpleName() + ")");
        }
        if (data.length > maxRawBytes) {
            return Result.fail("is larger than " + maxRawBytes + " bytes and cannot be fully verified");
        }

        for (int i = 0; i < filters.size(); i++) {
            String name = normalise(filters.get(i));
            boolean last = i == filters.size() - 1;
            String layer = "layer " + (i + 1) + " of " + filters.size() + " (/" + filters.get(i) + ")";
            if (onlyPadding(data) && !"DCTDecode".equals(name)) {
                // Empty layer (PDFBox itself writes these for empty content):
                // there is nothing in it that could be hidden.
                data = new byte[0];
                continue;
            }
            // The final layer of an image is raw pixels: count it, do not keep it.
            Out out = image && last ? Out.counting(maxPixelBytes) : Out.keeping(maxDecodedBytes);
            try {
                switch (name) {
                    case "FlateDecode" -> data = inflate(data, out);
                    case "ASCII85Decode" -> data = ascii85(data, out);
                    case "ASCIIHexDecode" -> data = asciiHex(data, out);
                    case "LZWDecode" -> data = lzw(data, earlyChange(stream, i), out);
                    case "RunLengthDecode" -> data = runLength(data, out);
                    case "DCTDecode" -> {
                        if (image && last) return new Result(null, false, data); // JPEG structure is checked by the caller
                        return Result.fail("uses JPEG compression in " + layer + " outside an image");
                    }
                    case "CCITTFaxDecode", "JBIG2Decode", "JPXDecode" -> {
                        if (image && last) return Result.ok(); // image codec; pixel data is not text-scanned
                        return Result.fail("uses image compression in " + layer + " outside an image");
                    }
                    case "Crypt" -> {
                        COSBase params = decodeParams(stream, i);
                        String cryptName = params instanceof COSDictionary d && d.getDictionaryObject(COSName.NAME)
                                instanceof COSName cn ? cn.getName() : "Identity";
                        if (!"Identity".equals(cryptName)) return Result.fail("uses a separately encrypted " + layer);
                    }
                    default -> {
                        return Result.fail("uses the unsupported filter /" + filters.get(i) + " in " + layer);
                    }
                }
            } catch (TooLarge ex) {
                return Result.bomb("expands beyond the safe size limit in " + layer);
            } catch (Incomplete ex) {
                return Result.fail("is incomplete in " + layer + ": " + ex.getMessage());
            }
        }
        return Result.ok();
    }

    // -------------------------------------------------------------- decoders

    /** Thrown when a layer does not decode completely. */
    static class Incomplete extends Exception {
        Incomplete(String message) { super(message); }
    }

    /** Thrown when a layer decodes to more than its size limit. */
    static final class TooLarge extends Incomplete {
        TooLarge() { super("expands beyond the safe size limit"); }
    }

    /** Decoder output with a size limit; optionally only counts the bytes. */
    static final class Out {
        private final ByteArrayOutputStream buffer;
        private final long max;
        private long size;

        private Out(boolean keep, long max) {
            this.buffer = keep ? new ByteArrayOutputStream() : null;
            this.max = max;
        }

        static Out keeping(long max) { return new Out(true, max); }
        static Out counting(long max) { return new Out(false, max); }

        void write(int b) throws TooLarge {
            if (++size > max) throw new TooLarge();
            if (buffer != null) buffer.write(b);
        }

        void write(byte[] b, int off, int len) throws TooLarge {
            size += len;
            if (size > max) throw new TooLarge();
            if (buffer != null) buffer.write(b, off, len);
        }

        long size() { return size; }

        byte[] bytes() { return buffer == null ? new byte[0] : buffer.toByteArray(); }
    }

    private static String normalise(String name) {
        return switch (name) {
            case "Fl" -> "FlateDecode";
            case "A85" -> "ASCII85Decode";
            case "AHx" -> "ASCIIHexDecode";
            case "LZW" -> "LZWDecode";
            case "RL" -> "RunLengthDecode";
            case "DCT" -> "DCTDecode";
            case "CCF" -> "CCITTFaxDecode";
            default -> name;
        };
    }

    private static boolean onlyPadding(byte[] b) {
        for (byte x : b) if (!isPadding(x & 0xFF)) return false;
        return true;
    }

    static boolean isPadding(int c) {
        return c == ' ' || c == '\r' || c == '\n' || c == '\t' || c == '\f' || c == 0;
    }

    private static void requireOnlyPadding(byte[] b, int from, String afterWhat) throws Incomplete {
        int extra = 0;
        int first = -1;
        for (int i = from; i < b.length; i++) {
            if (!isPadding(b[i] & 0xFF)) {
                extra++;
                if (first < 0) first = i;
            }
        }
        if (extra > 0) {
            throw new Incomplete(extra + " byte(s) of extra data after " + afterWhat + " (first at byte " + first
                    + ": " + UploadInspector.excerpt(b, first, 40) + ")");
        }
    }

    static byte[] inflate(byte[] raw, long max) throws Incomplete { return inflate(raw, Out.keeping(max)); }

    static byte[] inflate(byte[] raw, Out first) throws Incomplete {
        String problem = "damaged compressed data";
        for (boolean nowrap : new boolean[]{false, true}) {
            Inflater inflater = new Inflater(nowrap);
            try {
                inflater.setInput(raw);
                Out out = nowrap ? (first.buffer == null ? Out.counting(first.max) : Out.keeping(first.max)) : first;
                byte[] buffer = new byte[64 * 1024];
                while (!inflater.finished()) {
                    int n = inflater.inflate(buffer);
                    out.write(buffer, 0, n);
                    if (n == 0 && !inflater.finished() && (inflater.needsInput() || inflater.needsDictionary())) {
                        throw new Incomplete("compressed data ends early (truncated after " + out.size() + " bytes)");
                    }
                }
                requireOnlyPadding(raw, raw.length - inflater.getRemaining(), "the end of the compressed data");
                return out.bytes();
            } catch (DataFormatException ex) {
                problem = "damaged compressed data (" + ex.getMessage() + ")";
            } finally {
                inflater.end();
            }
        }
        throw new Incomplete(problem);
    }

    static byte[] ascii85(byte[] in) throws Incomplete { return ascii85(in, Out.keeping(Long.MAX_VALUE)); }

    static byte[] ascii85(byte[] in, Out out) throws Incomplete {
        long value = 0;
        int count = 0;
        int i = 0;
        boolean ended = false;
        for (; i < in.length; i++) {
            int c = in[i] & 0xFF;
            if (isPadding(c)) continue;
            if (c == '~') {
                if (i + 1 >= in.length || in[i + 1] != '>') throw new Incomplete("'~' not followed by '>'");
                i += 2;
                ended = true;
                break;
            }
            if (c == 'z') {
                if (count != 0) throw new Incomplete("'z' inside a group at byte " + i);
                out.write(0); out.write(0); out.write(0); out.write(0);
                continue;
            }
            if (c < '!' || c > 'u') throw new Incomplete("invalid ASCII85 character at byte " + i);
            value = value * 85 + (c - '!');
            if (++count == 5) {
                if (value > 0xFFFFFFFFL) throw new Incomplete("ASCII85 group out of range at byte " + i);
                out.write((int) (value >>> 24)); out.write((int) (value >>> 16));
                out.write((int) (value >>> 8)); out.write((int) value);
                value = 0;
                count = 0;
            }
        }
        // The PDF format requires '~>'. Without it a cut-off stream cannot be told
        // apart from a complete one, so it is refused.
        if (!ended) throw new Incomplete("no '~>' end marker");
        if (count == 1) throw new Incomplete("incomplete final ASCII85 group");
        if (count > 1) {
            for (int k = count; k < 5; k++) value = value * 85 + 84;
            for (int k = 0; k < count - 1; k++) out.write((int) (value >>> (24 - 8 * k)));
        }
        requireOnlyPadding(in, i, "the '~>' end marker");
        return out.bytes();
    }

    static byte[] asciiHex(byte[] in) throws Incomplete { return asciiHex(in, Out.keeping(Long.MAX_VALUE)); }

    static byte[] asciiHex(byte[] in, Out out) throws Incomplete {
        int high = -1;
        int i = 0;
        boolean ended = false;
        for (; i < in.length; i++) {
            int c = in[i] & 0xFF;
            if (isPadding(c)) continue;
            if (c == '>') { i++; ended = true; break; }
            int v = Character.digit(c, 16);
            if (v < 0) throw new Incomplete("invalid hex character at byte " + i);
            if (high < 0) { high = v; } else { out.write(high << 4 | v); high = -1; }
        }
        // A missing '>' is tolerated (PDFBox itself omits it): every byte was a
        // valid hex digit, so nothing can be hidden after the data.
        if (high >= 0) out.write(high << 4);
        if (ended) requireOnlyPadding(in, i, "the '>' end marker");
        return out.bytes();
    }

    static byte[] runLength(byte[] in, long max) throws Incomplete { return runLength(in, Out.keeping(max)); }

    static byte[] runLength(byte[] in, Out out) throws Incomplete {
        int i = 0;
        while (i < in.length) {
            int len = in[i++] & 0xFF;
            if (len == 128) {
                requireOnlyPadding(in, i, "the end-of-data marker");
                return out.bytes();
            }
            if (len < 128) {
                if (i + len + 1 > in.length) throw new Incomplete("literal run cut off at byte " + (i - 1));
                out.write(in, i, len + 1);
                i += len + 1;
            } else {
                if (i >= in.length) throw new Incomplete("repeat run cut off at byte " + (i - 1));
                int b = in[i++];
                for (int k = 0; k < 257 - len; k++) out.write(b);
            }
        }
        // No end-of-data marker (128): a cut-off stream looks exactly like this.
        throw new Incomplete("no end-of-data marker (data may be cut off)");
    }

    static byte[] lzw(byte[] in, int earlyChange, long max) throws Incomplete {
        return lzw(in, earlyChange, Out.keeping(max));
    }

    static byte[] lzw(byte[] in, int earlyChange, Out out) throws Incomplete {
        byte[][] table = new byte[4096][];
        for (int i = 0; i < 256; i++) table[i] = new byte[]{(byte) i};
        int next = 258;
        int width = 9;
        byte[] previous = null;
        long bitPos = 0;
        long totalBits = (long) in.length * 8;
        while (true) {
            // Same rule as the PDF specification / PDFBox: width depends on table size.
            int size = next + earlyChange;
            width = size >= 2048 ? 12 : size >= 1024 ? 11 : size >= 512 ? 10 : 9;
            if (bitPos + width > totalBits) break;
            int code = 0;
            for (int k = 0; k < width; k++, bitPos++) {
                code = (code << 1) | ((in[(int) (bitPos >>> 3)] >>> (7 - (bitPos & 7))) & 1);
            }
            if (code == 256) { // clear table
                next = 258;
                previous = null;
                continue;
            }
            if (code == 257) { // end of data
                int afterByte = (int) ((bitPos + 7) >>> 3);
                requireOnlyPadding(in, afterByte, "the LZW end-of-data code");
                return out.bytes();
            }
            byte[] entry;
            if (code < next && table[code] != null) {
                entry = table[code];
            } else if (code == next && previous != null) {
                entry = java.util.Arrays.copyOf(previous, previous.length + 1);
                entry[previous.length] = previous[0];
            } else {
                throw new Incomplete("invalid LZW code " + code + " at bit " + (bitPos - width));
            }
            out.write(entry, 0, entry.length);
            if (previous != null && next < 4096) {
                byte[] added = java.util.Arrays.copyOf(previous, previous.length + 1);
                added[previous.length] = entry[0];
                table[next++] = added;
            }
            previous = entry;
        }
        // No end-of-data code (257): a cut-off stream looks exactly like this.
        throw new Incomplete("no LZW end-of-data code (data may be cut off)");
    }

    private static COSBase decodeParams(COSStream stream, int index) {
        COSBase p = stream.getDictionaryObject(COSName.DECODE_PARMS, COSName.DP);
        if (p instanceof COSArray a) return index < a.size() ? a.getObject(index) : null;
        return index == 0 ? p : null;
    }

    private static int earlyChange(COSStream stream, int index) {
        COSBase p = decodeParams(stream, index);
        if (p instanceof COSDictionary d) return d.getInt(COSName.EARLY_CHANGE, 1) == 0 ? 0 : 1;
        return 1;
    }
}
