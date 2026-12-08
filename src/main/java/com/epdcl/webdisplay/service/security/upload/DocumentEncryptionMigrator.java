package com.epdcl.webdisplay.service.security.upload;

import com.epdcl.webdisplay.entity.CustomerAddressChangeRequest;
import com.epdcl.webdisplay.entity.CustomerIdDocument;
import com.epdcl.webdisplay.repo.CustomerAddressChangeRequestRepository;
import com.epdcl.webdisplay.repo.CustomerIdDocumentRepository;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Encrypts customer documents that were stored before encryption was added.
 * Runs once in the background after start-up (and is safe to run again: files
 * that are already encrypted are skipped).
 *
 * <p>Each file is bound to the customer who owns it, found through the document
 * or address-change row that points to it. Files that no row points to are not
 * used by the app; they are left untouched and listed ("not linked").
 *
 * <p>For each unencrypted file: encrypt, decrypt again and compare with the
 * original, write to a temporary file, then atomically replace the original,
 * and read it back once more. If any step fails the original file is kept
 * unchanged. The app reads both formats, so documents stay viewable throughout.
 */
@Component
public class DocumentEncryptionMigrator {

    private static final Logger log = LogManager.getLogger(DocumentEncryptionMigrator.class);
    private static final String TMP_PREFIX = ".wdenc-";

    public record Result(int encrypted, int alreadyEncrypted, int failed, List<String> failures,
                         int notLinked, List<String> notLinkedFiles) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("encrypted", encrypted);
            m.put("alreadyEncrypted", alreadyEncrypted);
            m.put("failed", failed);
            m.put("failures", failures);
            m.put("notLinked", notLinked);
            m.put("notLinkedFiles", notLinkedFiles);
            return m;
        }
    }

    private final DocumentCipher cipher;
    private final CustomerIdDocumentRepository documents;
    private final CustomerAddressChangeRequestRepository addressChanges;
    private final Path dir;
    private final boolean enabled;
    private volatile Result last;

    public DocumentEncryptionMigrator(DocumentCipher cipher,
                                      CustomerIdDocumentRepository documents,
                                      CustomerAddressChangeRequestRepository addressChanges,
                                      @Value("${app.document.upload-dir}") String uploadDir,
                                      @Value("${app.document.encryption.migrate-existing:true}") boolean enabled) {
        this.cipher = cipher;
        this.documents = documents;
        this.addressChanges = addressChanges;
        this.dir = Path.of(uploadDir).toAbsolutePath().normalize();
        this.enabled = enabled;
    }

    /** Stored file path -> owning customer, from every document and address-change row. */
    private Map<Path, Long> owners() {
        Map<Path, Long> m = new java.util.HashMap<>();
        for (CustomerIdDocument d : documents.findAll()) {
            if (d.getFilePath() != null && d.getCustomer() != null) {
                m.put(Path.of(d.getFilePath()).toAbsolutePath().normalize(), d.getCustomer().getCustomerId());
            }
        }
        for (CustomerAddressChangeRequest r : addressChanges.findAll()) {
            if (r.getProofStoragePath() != null) {
                m.put(Path.of(r.getProofStoragePath()).toAbsolutePath().normalize(), r.getCustomerId());
            }
        }
        return m;
    }

    public Result lastResult() {
        return last;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (!enabled || !cipher.isEnabled()) return;
        Thread t = new Thread(() -> {
            try {
                Result r = migrate();
                if (r.encrypted() > 0 || r.failed() > 0 || r.notLinked() > 0) {
                    log.warn("DOCUMENT_ENCRYPTION_MIGRATION encrypted={} alreadyEncrypted={} failed={} {} "
                                    + "notLinked={} (files no document refers to, left unchanged) {}",
                            r.encrypted(), r.alreadyEncrypted(), r.failed(), r.failures(),
                            r.notLinked(), r.notLinkedFiles());
                } else {
                    log.info("Document encryption: all {} stored documents are encrypted.", r.alreadyEncrypted());
                }
            } catch (RuntimeException ex) {
                log.error("Document encryption migration stopped: {}", ex.toString());
            }
        }, "document-encryption-migration");
        t.setDaemon(true);
        t.start();
    }

    /** Encrypts every unencrypted document. Safe to run repeatedly. */
    public synchronized Result migrate() {
        int done = 0, already = 0, failed = 0, notLinked = 0;
        List<String> failures = new java.util.ArrayList<>();
        List<String> unlinked = new java.util.ArrayList<>();
        if (!cipher.isEnabled() || !Files.isDirectory(dir)) {
            last = new Result(0, 0, 0, List.of(), 0, List.of());
            return last;
        }
        Map<Path, Long> owners = owners();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(dir)) {
            files = walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> !p.getFileName().toString().startsWith(TMP_PREFIX))
                    .toList();
        } catch (IOException ex) {
            throw new IllegalStateException("Could not list " + dir + ": " + ex.getMessage(), ex);
        }
        for (Path file : files) {
            try {
                Long owner = owners.get(file.toAbsolutePath().normalize());
                if (owner == null) {
                    if (DocumentCipher.isEncrypted(Files.readAllBytes(file))) {
                        already++;
                    } else {
                        notLinked++;
                        unlinked.add(dir.relativize(file).toString());
                    }
                    continue;
                }
                if (encryptOne(file, owner)) done++; else already++;
            } catch (IOException | RuntimeException ex) {
                failed++;
                failures.add(dir.relativize(file) + ": " + ex.getMessage());
            }
        }
        last = new Result(done, already, failed, failures.size() > 20 ? failures.subList(0, 20) : failures,
                notLinked, unlinked.size() > 20 ? unlinked.subList(0, 20) : unlinked);
        return last;
    }

    /** Returns true if the file was encrypted now, false if it already was. */
    boolean encryptOne(Path file, Long owner) throws IOException {
        byte[] original = Files.readAllBytes(file);
        if (DocumentCipher.isEncrypted(original)) return false;

        String name = file.getFileName().toString();
        byte[] encrypted = cipher.encrypt(name, owner, original);
        if (!Arrays.equals(cipher.decrypt(name, owner, encrypted), original)) {
            throw new IOException("verification failed before writing; original kept");
        }

        Path tmp = file.resolveSibling(TMP_PREFIX + name);
        Files.deleteIfExists(tmp);
        try {
            Files.write(tmp, encrypted, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            try {
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // not a POSIX file system
            }
            // Only replace the original if it was not changed in the meantime.
            if (!Arrays.equals(Files.readAllBytes(file), original)) {
                throw new IOException("file changed during encryption; original kept, will retry next start");
            }
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }

        // Final check on what is now on disk; put the original back if it does not read correctly.
        byte[] onDisk = Files.readAllBytes(file);
        if (!Arrays.equals(cipher.decrypt(name, owner, onDisk), original)) {
            Files.write(file, original, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            throw new IOException("verification failed after writing; original restored");
        }
        return true;
    }
}
