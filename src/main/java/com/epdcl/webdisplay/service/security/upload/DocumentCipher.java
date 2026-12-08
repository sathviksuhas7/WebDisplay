package com.epdcl.webdisplay.service.security.upload;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.ArrayList;
import java.util.Base64;
import java.util.stream.Stream;

/**
 * Encrypts accepted customer documents (ID documents, address proofs) at rest
 * with AES-256-GCM, the same algorithm the upload quarantine already uses.
 *
 * <p>File format: "WDDOC2" | 12-byte random IV | ciphertext + 16-byte tag.
 * The authenticated data binds each file to (a) its stored file name, a random
 * UUID created for exactly one document and kept in that document's database
 * row, and (b) the id of the customer who owns it. So a file cannot be swapped
 * to another document or another customer (on disk or by editing the database
 * path), and any change to the bytes is detected when it is read.
 *
 * <p>Key: app.document.encryption.key (Base64, 32 bytes) or, if empty, the key
 * file app.document.encryption.key-file (created on first start with mode 600).
 * The key file lives outside the documents folder and must be backed up
 * separately: without it encrypted documents cannot be read.
 */
@Component
public class DocumentCipher {

    private static final Logger log = LogManager.getLogger(DocumentCipher.class);
    static final byte[] MAGIC = "WDDOC2".getBytes(StandardCharsets.US_ASCII);
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final boolean enabled;
    private final byte[] key;

    @org.springframework.beans.factory.annotation.Autowired
    public DocumentCipher(@Value("${app.document.encryption.enabled:true}") boolean enabled,
                          @Value("${app.document.encryption.key:}") String configuredKey,
                          @Value("${app.document.encryption.key-file:${user.home}/webdisplay-secure-storage/keys/document.key}") String keyFile,
                          @Value("${app.document.upload-dir}") String uploadDir) throws IOException {
        this.enabled = enabled;
        this.key = enabled ? loadKey(configuredKey, Path.of(keyFile), Path.of(uploadDir)) : null;
    }

    /** For tests. */
    public DocumentCipher(byte[] key) {
        this.enabled = key != null;
        this.key = key == null ? null : key.clone();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public static boolean isEncrypted(byte[] data) {
        return data != null && data.length >= MAGIC.length + IV_BYTES + 16
                && Arrays.equals(Arrays.copyOf(data, MAGIC.length), MAGIC);
    }

    /** Encrypts for storage under this file name for this customer (plain bytes when encryption is off). */
    public byte[] encrypt(String fileName, Long ownerCustomerId, byte[] plain) throws IOException {
        if (!enabled) return plain;
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            c.updateAAD(aad(fileName, ownerCustomerId));
            byte[] ct = c.doFinal(plain);
            return ByteBuffer.allocate(MAGIC.length + IV_BYTES + ct.length).put(MAGIC).put(iv).put(ct).array();
        } catch (GeneralSecurityException ex) {
            throw new IOException("Could not encrypt the document.", ex);
        }
    }

    /** Reads stored bytes: decrypts encrypted files, returns older unencrypted files as they are. */
    public byte[] decrypt(String fileName, Long ownerCustomerId, byte[] stored) throws IOException {
        if (!isEncrypted(stored)) return stored;
        if (key == null) {
            throw new IOException("This document is encrypted but document encryption is turned off (no key).");
        }
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, stored, MAGIC.length, IV_BYTES));
            c.updateAAD(aad(fileName, ownerCustomerId));
            return c.doFinal(stored, MAGIC.length + IV_BYTES, stored.length - MAGIC.length - IV_BYTES);
        } catch (javax.crypto.AEADBadTagException ex) {
            throw new IOException("Document '" + fileName + "' failed its integrity check: it was changed, "
                    + "renamed, belongs to another customer, or the document key is wrong.");
        } catch (GeneralSecurityException ex) {
            throw new IOException("Could not decrypt the document.", ex);
        }
    }

    private static byte[] aad(String fileName, Long ownerCustomerId) {
        return ("webdisplay-document:v2|file:" + fileName + "|customer:"
                + (ownerCustomerId == null ? "none" : ownerCustomerId)).getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------ key

    static byte[] loadKey(String configured, Path keyFile, Path uploadDir) throws IOException {
        if (configured != null && !configured.isBlank()) {
            return checkLength(decode(configured.trim()));
        }
        Path file = keyFile.toAbsolutePath().normalize();
        if (file.startsWith(uploadDir.toAbsolutePath().normalize())) {
            throw new IllegalStateException("app.document.encryption.key-file must not be inside the documents folder.");
        }
        if (Files.isSymbolicLink(file)) {
            throw new IllegalStateException("Document key file must not be a symbolic link: " + file);
        }
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return checkLength(decode(Files.readString(file).trim()));
        }
        if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            // Neither "exists" nor "does not exist": the folder cannot be checked.
            throw new IllegalStateException("Cannot tell whether the document key file " + file
                    + " exists (check the folder's permissions). No new key was created.");
        }
        // No key yet. Refuse to create a new one if encrypted documents already
        // exist: they could never be read with a new key.
        if (containsEncryptedFile(uploadDir)) {
            throw new IllegalStateException("Encrypted customer documents exist in " + uploadDir
                    + " but the document key " + file + " is missing. Restore the key from your safe copy "
                    + "(see docs/INCIDENT-RUNBOOK.md); a new key would make the documents unreadable.");
        }
        byte[] k = new byte[32];
        RANDOM.nextBytes(k);
        Files.createDirectories(file.getParent());
        try {
            Files.setPosixFilePermissions(file.getParent(), PosixFilePermissions.fromString("rwx------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // not a POSIX file system
        }
        Files.write(file, (Base64.getEncoder().encodeToString(k) + "\n").getBytes(StandardCharsets.US_ASCII),
                StandardOpenOption.CREATE_NEW);
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // not a POSIX file system
        }
        log.warn("A new document encryption key was created at {}. BACK IT UP somewhere safe and separate: "
                + "without it encrypted customer documents cannot be read.", file);
        return k;
    }

    /**
     * True if any file under {@code dir} is an encrypted document. Used only to decide whether a
     * new key may be created, so an uncertain answer is never "false": if the folder or any file
     * in it cannot be read, this throws and no key is created.
     */
    static boolean containsEncryptedFile(Path dir) {
        if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return false; // no documents folder yet: a genuinely fresh setup
        }
        if (!Files.isDirectory(dir)) {
            throw new IllegalStateException("Cannot check " + dir + " for encrypted documents: it is not a "
                    + "readable folder. No new document key was created.");
        }
        List<Path> unreadable = new ArrayList<>();
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) continue;
                try (var in = Files.newInputStream(p)) {
                    if (Arrays.equals(in.readNBytes(MAGIC.length), MAGIC)) {
                        return true;
                    }
                } catch (IOException ex) {
                    unreadable.add(p);
                }
            }
        } catch (IOException | UncheckedIOException ex) {
            throw new IllegalStateException("Could not check every file in " + dir + " for encrypted documents ("
                    + ex.getMessage() + "). No new document key was created.", ex);
        }
        if (!unreadable.isEmpty()) {
            throw new IllegalStateException(unreadable.size() + " document(s) in " + dir + " could not be read, so it "
                    + "is not certain that no encrypted documents exist. No new document key was created. "
                    + "Fix the file permissions or restore the original key. First unreadable file: " + unreadable.get(0));
        }
        return false;
    }

    private static byte[] decode(String b64) {
        try {
            return Base64.getDecoder().decode(b64);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("The document encryption key is not valid Base64.");
        }
    }

    private static byte[] checkLength(byte[] k) {
        if (k.length != 32) throw new IllegalStateException("The document encryption key must be 32 bytes (256 bits).");
        return k;
    }
}
