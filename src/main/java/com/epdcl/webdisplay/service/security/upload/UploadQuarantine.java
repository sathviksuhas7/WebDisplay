
package com.epdcl.webdisplay.service.security.upload;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public class UploadQuarantine {

    public static final Pattern REFERENCE =
            Pattern.compile("UPL-\\d{8}-\\d{6}-[0-9A-F]{6}");

    private static final byte[] MAGIC =
            "WDQ1".getBytes(StandardCharsets.US_ASCII);

    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Set<PosixFilePermission> DIRECTORY_PERMISSIONS =
            PosixFilePermissions.fromString("rwx------");

    private static final Set<PosixFilePermission> FILE_PERMISSIONS =
            PosixFilePermissions.fromString("rw-------");

    private final Path dir;
    private final String configuredKey;
    private final long maxTotalBytes;

    public UploadQuarantine(Path dir, String configuredKeyBase64,
                            long maxTotalBytes) {
        this.dir = dir.toAbsolutePath().normalize();
        this.configuredKey = configuredKeyBase64 == null
                ? "" : configuredKeyBase64.trim();
        this.maxTotalBytes = maxTotalBytes;
    }

    /** Saves the encrypted original upload. */
    public synchronized String storeSample(String reference, byte[] original) {
        try {
            validateReference(reference);
            ensureDir();

            if (original == null) {
                throw new IOException("Original upload is null.");
            }

            if (currentSize() + original.length > maxTotalBytes) {
                return "NOT STORED - quarantine size limit reached ("
                        + maxTotalBytes + " bytes)";
            }

            byte[] encrypted = encrypt(original);
            Path target = dir.resolve(reference + ".sample.enc");

            writeOwnerOnly(target, encrypted);

            return "STORED encrypted as " + target.getFileName();

        } catch (IOException | GeneralSecurityException | RuntimeException ex) {
            return "NOT STORED - " + ex.getClass().getSimpleName()
                    + ": " + ex.getMessage();
        }
    }

    /** Stores the incident report. */
    public synchronized void storeReport(String reference, String json)
            throws IOException {

        validateReference(reference);
        ensureDir();

        if (json == null) {
            throw new IOException("Incident report is null.");
        }

        writeOwnerOnly(
                dir.resolve(reference + ".json"),
                json.getBytes(StandardCharsets.UTF_8)
        );
    }

    /** Returns newest reports first. */
    public List<String> latestReports(int limit) throws IOException {
        if (limit <= 0) {
            return List.of();
        }

        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }

        verifyDirectory();

        List<Path> files = new ArrayList<>();

        try (DirectoryStream<Path> ds =
                     Files.newDirectoryStream(dir, "UPL-*.json")) {
            ds.forEach(files::add);
        }

        files.sort(
                Comparator.comparing(
                        (Path p) -> p.getFileName().toString()
                ).reversed()
        );

        List<String> out = new ArrayList<>();

        for (Path p : files.subList(0, Math.min(limit, files.size()))) {
            if (Files.isSymbolicLink(p)
                    || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }

            out.add(Files.readString(p, StandardCharsets.UTF_8));
        }

        return out;
    }

    public Optional<String> report(String reference) throws IOException {
        if (reference == null
                || !REFERENCE.matcher(reference).matches()) {
            return Optional.empty();
        }

        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }

        verifyDirectory();

        Path p = dir.resolve(reference + ".json").normalize();

        if (!p.startsWith(dir)
                || Files.isSymbolicLink(p)
                || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }

        return Optional.of(
                Files.readString(p, StandardCharsets.UTF_8)
        );
    }

    // ------------------------------------------------------------
    // Directory security
    // ------------------------------------------------------------

    private void ensureDir() throws IOException {
        if (Files.isSymbolicLink(dir)) {
            throw new IOException(
                    "Quarantine directory must not be a symbolic link."
            );
        }

        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(dir);
        }

        verifyDirectory();

        // Enforce permissions every time, including existing directories.
        try {
            Files.setPosixFilePermissions(dir, DIRECTORY_PERMISSIONS);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX systems must rely on their filesystem ACLs.
        }
    }

    private void verifyDirectory() throws IOException {
        if (Files.isSymbolicLink(dir)) {
            throw new IOException(
                    "Quarantine directory must not be a symbolic link."
            );
        }

        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(
                    "Quarantine path is not a valid directory."
            );
        }
    }

    // ------------------------------------------------------------
    // Storage
    // ------------------------------------------------------------

    private long currentSize() throws IOException {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(p -> Files.isRegularFile(
                            p, LinkOption.NOFOLLOW_LINKS))
                    .mapToLong(p -> {
                        try {
                            return Files.size(p);
                        } catch (IOException e) {
                            return 0;
                        }
                    })
                    .sum();
        }
    }

    private static void writeOwnerOnly(Path target, byte[] content)
            throws IOException {

        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(
                    "Refusing to overwrite existing file: "
                            + target.getFileName()
            );
        }

        if (Files.isSymbolicLink(target)) {
            throw new IOException(
                    "Refusing to write through a symbolic link."
            );
        }

        try {
            Files.createFile(
                    target,
                    PosixFilePermissions.asFileAttribute(FILE_PERMISSIONS)
            );
        } catch (UnsupportedOperationException ex) {
            Files.createFile(target);
        } catch (FileAlreadyExistsException ex) {
            throw new IOException(
                    "Refusing to overwrite " + target.getFileName(), ex
            );
        }

        try {
            Files.write(
                    target,
                    content,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING
            );
        } catch (IOException ex) {
            // Do not leave a partially written sensitive file behind.
            try {
                Files.deleteIfExists(target);
            } catch (IOException cleanupError) {
                ex.addSuppressed(cleanupError);
            }
            throw ex;
        }
    }

    // ------------------------------------------------------------
    // Encryption key
    // ------------------------------------------------------------

    private byte[] key() throws IOException {
        if (!configuredKey.isEmpty()) {
            final byte[] configured;

            try {
                configured = Base64.getDecoder().decode(configuredKey);
            } catch (IllegalArgumentException ex) {
                throw new IOException(
                        "Configured quarantine key is not valid Base64.", ex
                );
            }

            if (configured.length != 32) {
                throw new IOException(
                        "Quarantine key must be exactly 32 bytes (Base64)."
                );
            }

            return configured;
        }

        Path keyFile = dir.resolve("quarantine.key");

        if (Files.isSymbolicLink(keyFile)) {
            throw new IOException(
                    "Quarantine key file must not be a symbolic link."
            );
        }

        if (!Files.exists(keyFile, LinkOption.NOFOLLOW_LINKS)) {
            byte[] generated = new byte[32];
            RANDOM.nextBytes(generated);

            try {
                writeOwnerOnly(
                        keyFile,
                        Base64.getEncoder().encode(generated)
                );
            } catch (IOException ex) {
                // Another application instance may have created the key.
                if (!Files.exists(keyFile, LinkOption.NOFOLLOW_LINKS)) {
                    throw ex;
                }
            }
        }

        if (Files.isSymbolicLink(keyFile)
                || !Files.isRegularFile(
                keyFile, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(
                    "Quarantine key path is not a regular file."
            );
        }

        // Enforce owner-only permissions on an existing key as well.
        try {
            Files.setPosixFilePermissions(keyFile, FILE_PERMISSIONS);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX systems must rely on their filesystem ACLs.
        }

        final byte[] decoded;

        try {
            String encoded = Files.readString(
                    keyFile, StandardCharsets.US_ASCII
            ).trim();

            decoded = Base64.getDecoder().decode(encoded);

        } catch (IllegalArgumentException ex) {
            throw new IOException(
                    "Stored quarantine key is not valid Base64.", ex
            );
        }

        if (decoded.length != 32) {
            throw new IOException(
                    "Stored quarantine key must be exactly 32 bytes."
            );
        }

        return decoded;
    }

    // ------------------------------------------------------------
    // AES-256-GCM encryption
    // ------------------------------------------------------------

    private byte[] encrypt(byte[] plain)
            throws IOException, GeneralSecurityException {

        byte[] iv = new byte[12];
        RANDOM.nextBytes(iv);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");

        cipher.init(
                Cipher.ENCRYPT_MODE,
                new SecretKeySpec(key(), "AES"),
                new GCMParameterSpec(128, iv)
        );

        byte[] body = cipher.doFinal(plain);

        byte[] out = new byte[MAGIC.length + iv.length + body.length];

        System.arraycopy(MAGIC, 0, out, 0, MAGIC.length);
        System.arraycopy(iv, 0, out, MAGIC.length, iv.length);
        System.arraycopy(
                body, 0, out, MAGIC.length + iv.length, body.length
        );

        return out;
    }

    private static void validateReference(String reference)
            throws IOException {

        if (reference == null
                || !REFERENCE.matcher(reference).matches()) {
            throw new IOException("Invalid quarantine reference.");
        }
    }
}
