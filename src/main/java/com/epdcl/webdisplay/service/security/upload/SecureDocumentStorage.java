
package com.epdcl.webdisplay.service.security.upload;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

@Component
public class SecureDocumentStorage {

    private static final Set<PosixFilePermission> DIR_PERMISSIONS =
            Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE
            );

    private static final Set<PosixFilePermission> FILE_PERMISSIONS =
            Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE
            );

    /** Stores a document for its owning customer (encrypted and bound to file name + customer). */
    public Path save(Path directory, String filename, byte[] bytes, Long ownerCustomerId)
            throws IOException {
        return write(directory, filename, bytes, ownerCustomerId);
    }

    public Path save(Path directory, String filename, byte[] bytes)
            throws IOException {
        return write(directory, filename, bytes, null);
    }

    private Path write(Path directory, String filename, byte[] bytes, Long ownerCustomerId)
            throws IOException {

        Files.createDirectories(directory);
        Path dir = directory.toAbsolutePath().normalize();

        if (Files.isSymbolicLink(dir) || !Files.isDirectory(dir)) {
            throw new IOException("Invalid document storage directory.");
        }

        setPermissions(dir, DIR_PERMISSIONS);

        Path destination = dir.resolve(filename).normalize();

        if (!destination.startsWith(dir)
                || Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid or existing document destination.");
        }

        try {
            // Accepted documents are stored encrypted (AES-256-GCM) when a cipher is configured.
            byte[] stored = cipher == null ? bytes
                    : cipher.encrypt(destination.getFileName().toString(), ownerCustomerId, bytes);
            Files.write(
                    destination,
                    stored,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
            );

            setPermissions(destination, FILE_PERMISSIONS);
            return destination;

        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(destination);
            throw ex;
        }
    }

    /**
     * Reads a stored document: encrypted files are decrypted and integrity-checked,
     * older unencrypted files are returned as they are (so both work during migration).
     */
    public byte[] read(Path file, Long ownerCustomerId) throws IOException {
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Document file not found.");
        }
        byte[] stored = Files.readAllBytes(file);
        if (cipher == null) {
            if (DocumentCipher.isEncrypted(stored)) {
                throw new IOException("This document is encrypted but document encryption is turned off.");
            }
            return stored;
        }
        return cipher.decrypt(file.getFileName().toString(), ownerCustomerId, stored);
    }

    // Encryption at rest (optional so existing constructors and tests stay the same).
    private DocumentCipher cipher;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCipher(DocumentCipher cipher) {
        this.cipher = cipher != null && cipher.isEnabled() ? cipher : null;
    }

    public void deleteOnRollback(Path file) {
        registerCleanup(file, false);
    }

    public void deleteAfterCommit(Path file) {
        registerCleanup(file, true);
    }

    private void registerCleanup(Path file, boolean deleteOnCommit) {
        if (file == null) {
            return;
        }

        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException(
                    "Document cleanup requires an active transaction."
            );
        }

        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        boolean shouldDelete = deleteOnCommit
                                ? status == STATUS_COMMITTED
                                : status != STATUS_COMMITTED;

                        if (shouldDelete) {
                            try {
                                Files.deleteIfExists(file);
                            } catch (IOException ex) {
                                System.err.println(
                                        "Could not clean up document file: "
                                                + file.getFileName()
                                );
                            }
                        }
                    }
                }
        );
    }

    private void setPermissions(
            Path path,
            Set<PosixFilePermission> permissions) throws IOException {

        try {
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException ignored) {
            // POSIX permissions are not supported on this filesystem.
        }
    }
}
