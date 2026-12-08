import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Encryption for WebDisplay backups (used by ops/backup.sh and ops/restore.sh).
 * Runs straight from source with the JDK: java ops/BackupCrypto.java <command> ...
 *
 *   genkey  <keyFile>                create a new random 256-bit key (file mode 600)
 *   encrypt <keyFile> <in|-> <out>   encrypt a file or stdin
 *   decrypt <keyFile> <in> <out|->   decrypt to a file or stdout; fails on ANY change
 *   sha256  <file>                   print the SHA-256 of a file
 *
 * Format: "WDBK1" | 4-byte random nonce prefix | chunks. Each chunk is
 * [4-byte length][AES-256-GCM ciphertext+tag] of up to 1 MiB plain text, with a
 * 12-byte nonce (prefix + 8-byte chunk number) and the chunk number plus a
 * "last chunk" flag as authenticated data. So a modified, reordered, swapped or
 * cut-off backup is always detected, and memory use stays small for big files.
 */
public class BackupCrypto {

    private static final byte[] MAGIC = "WDBK1".getBytes(StandardCharsets.US_ASCII);
    private static final int CHUNK = 1 << 20;

    public static void main(String[] a) {
        try {
            run(a);
        } catch (EOFException ex) {
            System.err.println("ERROR: Backup file is cut off (incomplete).");
            System.exit(1);
        } catch (Exception ex) {
            System.err.println("ERROR: " + ex.getMessage());
            System.exit(1);
        }
    }

    static void run(String[] a) throws Exception {
        if (a.length < 2) usage();
        switch (a[0]) {
            case "genkey" -> genkey(Path.of(a[1]));
            case "encrypt" -> { need(a, 4); try (InputStream in = open(a[2]); OutputStream out = create(a[3])) { encrypt(key(a[1]), in, out); } }
            case "decrypt" -> { need(a, 4); try (InputStream in = open(a[2]); OutputStream out = create(a[3])) { decrypt(key(a[1]), in, out); } }
            case "sha256" -> System.out.println(sha256(Path.of(a[1])));
            default -> usage();
        }
    }

    static void genkey(Path file) throws IOException {
        if (Files.exists(file)) throw new IOException("Key file already exists: " + file + " (not overwritten)");
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        Files.writeString(file, Base64.getEncoder().encodeToString(k) + "\n", StandardOpenOption.CREATE_NEW);
        try { Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------")); } catch (UnsupportedOperationException ignored) { }
        System.err.println("New backup key created: " + file + "  -> copy it somewhere safe (not next to the backups).");
    }

    static byte[] key(String file) throws IOException {
        byte[] k = Base64.getDecoder().decode(Files.readString(Path.of(file)).trim());
        if (k.length != 32) throw new IOException("Backup key must be 32 bytes (base64).");
        return k;
    }

    static void encrypt(byte[] key, InputStream in, OutputStream out) throws Exception {
        byte[] prefix = new byte[4];
        new SecureRandom().nextBytes(prefix);
        out.write(MAGIC);
        out.write(prefix);
        DataOutputStream dout = new DataOutputStream(out);
        byte[] cur = readChunk(in);
        long n = 0;
        while (true) {
            byte[] next = cur.length < CHUNK ? new byte[0] : readChunk(in);
            boolean last = next.length == 0;
            byte[] ct = gcm(Cipher.ENCRYPT_MODE, key, prefix, n, last, cur);
            dout.writeInt(ct.length);
            dout.write(ct);
            n++;
            if (last) break;
            cur = next;
        }
        dout.flush();
    }

    static void decrypt(byte[] key, InputStream in, OutputStream out) throws Exception {
        DataInputStream din = new DataInputStream(in);
        byte[] magic = new byte[MAGIC.length];
        din.readFully(magic);
        if (!java.util.Arrays.equals(magic, MAGIC)) throw new IOException("Not a WebDisplay backup file.");
        byte[] prefix = new byte[4];
        din.readFully(prefix);
        long n = 0;
        int len = readLen(din);
        while (true) {
            if (len < 16 || len > CHUNK + 16) throw new IOException("Backup file is damaged (bad chunk).");
            byte[] ct = new byte[len];
            din.readFully(ct);
            int nextLen = readLen(din);
            boolean last = nextLen == -1;
            byte[] pt;
            try {
                pt = gcm(Cipher.DECRYPT_MODE, key, prefix, n, last, ct);
            } catch (javax.crypto.AEADBadTagException ex) {
                throw new IOException("Backup file was modified, cut off, or the key is wrong.");
            }
            out.write(pt);
            n++;
            if (last) break;
            len = nextLen;
        }
        out.flush();
    }

    private static byte[] gcm(int mode, byte[] key, byte[] prefix, long n, boolean last, byte[] data) throws Exception {
        byte[] iv = ByteBuffer.allocate(12).put(prefix).putLong(n).array();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        c.updateAAD(ByteBuffer.allocate(9).putLong(n).put((byte) (last ? 1 : 0)).array());
        return c.doFinal(data);
    }

    private static int readLen(DataInputStream din) throws IOException {
        int b1 = din.read();
        if (b1 == -1) return -1;
        return (b1 << 24) | (din.readUnsignedByte() << 16) | (din.readUnsignedByte() << 8) | din.readUnsignedByte();
    }

    private static byte[] readChunk(InputStream in) throws IOException {
        return in.readNBytes(CHUNK);
    }

    static String sha256(Path f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) > 0) md.update(buf, 0, r);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static InputStream open(String p) throws IOException {
        return new BufferedInputStream(p.equals("-") ? System.in : Files.newInputStream(Path.of(p)), 1 << 16);
    }

    private static OutputStream create(String p) throws IOException {
        return new BufferedOutputStream(p.equals("-") ? System.out
                : Files.newOutputStream(Path.of(p), StandardOpenOption.CREATE_NEW), 1 << 16);
    }

    private static void need(String[] a, int n) { if (a.length < n) usage(); }

    private static void usage() {
        System.err.println("usage: java BackupCrypto.java genkey <key> | encrypt <key> <in|-> <out> | decrypt <key> <in> <out|-> | sha256 <file>");
        System.exit(2);
    }
}
