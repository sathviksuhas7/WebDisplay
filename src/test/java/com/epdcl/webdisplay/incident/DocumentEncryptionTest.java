package com.epdcl.webdisplay.incident;

import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.CustomerAddressChangeRequest;
import com.epdcl.webdisplay.entity.CustomerIdDocument;
import com.epdcl.webdisplay.repo.CustomerAddressChangeRequestRepository;
import com.epdcl.webdisplay.repo.CustomerIdDocumentRepository;
import com.epdcl.webdisplay.service.security.upload.DocumentCipher;
import com.epdcl.webdisplay.service.security.upload.DocumentEncryptionMigrator;
import com.epdcl.webdisplay.service.security.upload.SecureDocumentStorage;
import com.epdcl.webdisplay.testsupport.Fakes;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** Feature 5: customer documents encrypted at rest, bound to file + customer, old files converted safely. */
class DocumentEncryptionTest {

    @TempDir Path root;
    private final byte[] key = new byte[32];
    private final byte[] pdf = "%PDF-1.4 customer aadhaar scan".getBytes(StandardCharsets.US_ASCII);
    private final Fakes.Table<CustomerIdDocument> docRows = new Fakes.Table<>();
    private final Fakes.Table<CustomerAddressChangeRequest> addressRows = new Fakes.Table<>();

    DocumentEncryptionTest() {
        new SecureRandom().nextBytes(key);
    }

    private SecureDocumentStorage storage(DocumentCipher cipher) {
        SecureDocumentStorage s = new SecureDocumentStorage();
        s.setCipher(cipher);
        return s;
    }

    private DocumentEncryptionMigrator migrator(DocumentCipher c, Path docs) {
        return new DocumentEncryptionMigrator(c, Fakes.repository(CustomerIdDocumentRepository.class, docRows),
                Fakes.repository(CustomerAddressChangeRequestRepository.class, addressRows), docs.toString(), true);
    }

    private void idDocumentRow(Path file, long customerId) {
        Customer c = new Customer();
        try {
            var f = Customer.class.getDeclaredField("customerId");
            f.setAccessible(true);
            f.set(c, customerId);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        CustomerIdDocument d = new CustomerIdDocument();
        d.setCustomer(c);
        d.setFilePath(file.toString());
        docRows.save(d);
    }

    private void addressRow(Path file, long customerId) {
        CustomerAddressChangeRequest r = new CustomerAddressChangeRequest();
        r.setCustomerId(customerId);
        r.setProofStoragePath(file.toString());
        addressRows.save(r);
    }

    @Test
    void newUploadsAreStoredEncryptedAndReadBackExactlyForTheirCustomer() throws Exception {
        Path docs = root.resolve("id-documents");
        Path saved = storage(new DocumentCipher(key)).save(docs, "doc-1.pdf", pdf, 7L);
        byte[] onDisk = Files.readAllBytes(saved);
        assertTrue(DocumentCipher.isEncrypted(onDisk));
        assertFalse(new String(onDisk, StandardCharsets.ISO_8859_1).contains("aadhaar"), "no readable content on disk");
        assertArrayEquals(pdf, storage(new DocumentCipher(key)).read(saved, 7L));
    }

    @Test
    void anotherCustomerTamperingRenamingOrAWrongKeyIsDetected() throws Exception {
        DocumentCipher c = new DocumentCipher(key);
        byte[] enc = c.encrypt("doc-1.pdf", 7L, pdf);

        assertThrows(IOException.class, () -> c.decrypt("doc-1.pdf", 8L, enc),
                "the database pointing customer 8's document at customer 7's file");
        assertThrows(IOException.class, () -> c.decrypt("doc-2.pdf", 7L, enc), "file swapped to another document");
        byte[] tampered = enc.clone();
        tampered[tampered.length - 5] ^= 1;
        assertThrows(IOException.class, () -> c.decrypt("doc-1.pdf", 7L, tampered), "changed bytes");
        assertThrows(IOException.class, () -> new DocumentCipher(new byte[32]).decrypt("doc-1.pdf", 7L, enc), "wrong key");
        assertThrows(IOException.class, () -> new DocumentCipher((byte[]) null).decrypt("doc-1.pdf", 7L, enc), "no key");
        assertFalse(Arrays.equals(enc, c.encrypt("doc-1.pdf", 7L, pdf)), "random IV: same file encrypts differently");
    }

    @Test
    void anEncryptedFileIsNeverServedRawWhenEncryptionIsOff() throws Exception {
        Path docs = root.resolve("id-documents");
        Path saved = storage(new DocumentCipher(key)).save(docs, "doc-1.pdf", pdf, 7L);
        assertThrows(IOException.class, () -> storage(null).read(saved, 7L));
    }

    @Test
    void olderUnencryptedFilesStillOpen() throws Exception {
        Path docs = Files.createDirectories(root.resolve("id-documents"));
        Path old = Files.write(docs.resolve("old.pdf"), pdf);
        assertArrayEquals(pdf, storage(new DocumentCipher(key)).read(old, 7L));
    }

    @Test
    void migrationEncryptsLinkedFilesForTheirOwnerVerifiesThemAndIsSafeToRepeat() throws Exception {
        Path docs = Files.createDirectories(root.resolve("id-documents"));
        Files.createDirectories(docs.resolve("address-proofs"));
        Path a = Files.write(docs.resolve("a.pdf"), pdf);
        byte[] png = new byte[300_000];
        new SecureRandom().nextBytes(png);
        Path b = Files.write(docs.resolve("address-proofs/b.png"), png);
        Path orphan = Files.write(docs.resolve("orphan.pdf"), pdf);
        Path already = storage(new DocumentCipher(key)).save(docs, "c.pdf", pdf, 5L);
        idDocumentRow(a, 5L);
        addressRow(b, 6L);
        idDocumentRow(already, 5L);

        DocumentCipher c = new DocumentCipher(key);
        DocumentEncryptionMigrator m = migrator(c, docs);
        DocumentEncryptionMigrator.Result r = m.migrate();
        assertEquals(2, r.encrypted());
        assertEquals(1, r.alreadyEncrypted());
        assertEquals(0, r.failed());
        assertEquals(1, r.notLinked(), "a file no document refers to is reported");
        assertEquals("orphan.pdf", r.notLinkedFiles().get(0));
        assertArrayEquals(pdf, Files.readAllBytes(orphan), "and left exactly as it was");

        assertArrayEquals(pdf, storage(c).read(a, 5L));
        assertArrayEquals(png, storage(c).read(b, 6L));
        assertThrows(IOException.class, () -> storage(c).read(b, 5L), "bound to its own customer");
        assertArrayEquals(pdf, storage(c).read(already, 5L));
        try (var left = Files.list(docs)) {
            assertTrue(left.noneMatch(p -> p.getFileName().toString().startsWith(".wdenc-")), "no temp files left");
        }

        DocumentEncryptionMigrator.Result again = m.migrate();
        assertEquals(0, again.encrypted());
        assertEquals(3, again.alreadyEncrypted());
    }

    @Test
    void aFileThatCannotBeConvertedIsLeftExactlyAsItWas() throws Exception {
        Path docs = Files.createDirectories(root.resolve("id-documents"));
        Path a = Files.write(docs.resolve("a.pdf"), pdf);
        idDocumentRow(a, 5L);
        DocumentCipher broken = new DocumentCipher(key) {
            @Override
            public byte[] decrypt(String fileName, Long owner, byte[] stored) {
                return new byte[]{1, 2, 3};
            }
        };
        DocumentEncryptionMigrator.Result r = migrator(broken, docs).migrate();
        assertEquals(1, r.failed());
        assertArrayEquals(pdf, Files.readAllBytes(a), "original untouched");
    }

    @Test
    void keyFileIsCreatedOnceOutsideTheDocumentsFolderAndNeverReplacedWhenDocumentsAreEncrypted() throws Exception {
        Path docs = Files.createDirectories(root.resolve("store/id-documents"));
        Path keyFile = root.resolve("store/keys/document.key");
        DocumentCipher first = new DocumentCipher(true, "", keyFile.toString(), docs.toString());
        assertTrue(Files.exists(keyFile));
        Path saved = storage(first).save(docs, "x.pdf", pdf, 1L);

        DocumentCipher second = new DocumentCipher(true, "", keyFile.toString(), docs.toString());
        assertArrayEquals(pdf, storage(second).read(saved, 1L), "same key reused after a restart");

        Files.delete(keyFile);
        IllegalStateException lost = assertThrows(IllegalStateException.class,
                () -> new DocumentCipher(true, "", keyFile.toString(), docs.toString()));
        assertTrue(lost.getMessage().contains("missing"), "refuses to start with a new key that could not read the documents");

        assertThrows(IllegalStateException.class,
                () -> new DocumentCipher(true, "", docs.resolve("k.key").toString(), docs.toString()),
                "key inside the documents folder is refused");
        assertThrows(IllegalStateException.class,
                () -> new DocumentCipher(true, "c2hvcnQ=", keyFile.toString(), docs.toString()), "key must be 32 bytes");
    }

    // ---- key-loss protection: an uncertain scan never leads to a new key

    /** Makes a path unreadable; false when that is impossible here (e.g. running as root). */
    private static boolean makeUnreadable(Path p) throws IOException {
        Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        return !Files.isReadable(p);
    }

    @Test
    void anUnreadableDocumentStopsKeyCreation() throws Exception {
        Path docs = Files.createDirectories(root.resolve("store/id-documents"));
        Files.write(docs.resolve("plain.pdf"), pdf);
        Path locked = Files.write(docs.resolve("maybe-encrypted.pdf"), new DocumentCipher(key).encrypt("maybe-encrypted.pdf", 1L, pdf));
        org.junit.jupiter.api.Assumptions.assumeTrue(makeUnreadable(locked), "needs a non-root user (root can read any file)");
        Path keyFile = root.resolve("store/keys/document.key");
        try {
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> new DocumentCipher(true, "", keyFile.toString(), docs.toString()));
            assertTrue(ex.getMessage().contains("could not be read"), ex.getMessage());
            assertFalse(Files.exists(keyFile), "no new key was created");
        } finally {
            Files.setPosixFilePermissions(locked, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        }
    }

    @Test
    void anUnreadableSubfolderStopsKeyCreation() throws Exception {
        Path docs = Files.createDirectories(root.resolve("store/id-documents"));
        Path sub = Files.createDirectories(docs.resolve("address-proofs"));
        Files.write(sub.resolve("x.png"), pdf);
        org.junit.jupiter.api.Assumptions.assumeTrue(makeUnreadable(sub), "needs a non-root user (root can read any file)");
        Path keyFile = root.resolve("store/keys/document.key");
        try {
            assertThrows(IllegalStateException.class, () -> new DocumentCipher(true, "", keyFile.toString(), docs.toString()));
            assertFalse(Files.exists(keyFile), "no new key was created");
        } finally {
            Files.setPosixFilePermissions(sub, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Test
    void aKeyFolderThatCannotBeCheckedNeverGetsANewKey() throws Exception {
        Path docs = Files.createDirectories(root.resolve("store/id-documents"));
        Path keys = Files.createDirectories(root.resolve("store/keys"));
        org.junit.jupiter.api.Assumptions.assumeTrue(makeUnreadable(keys), "needs a non-root user (root can read any file)");
        try {
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> new DocumentCipher(true, "", keys.resolve("document.key").toString(), docs.toString()));
            assertTrue(ex.getMessage().contains("Cannot tell whether"), ex.getMessage());
        } finally {
            Files.setPosixFilePermissions(keys, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        assertFalse(Files.exists(keys.resolve("document.key")), "no new key was created");
    }

    @Test
    void aDocumentsPathThatIsNotAFolderStopsKeyCreation() throws Exception {
        Path notAFolder = Files.write(Files.createDirectories(root.resolve("store")).resolve("id-documents"), pdf);
        Path keyFile = root.resolve("store/keys/document.key");
        assertThrows(IllegalStateException.class,
                () -> new DocumentCipher(true, "", keyFile.toString(), notAFolder.toString()));
        assertFalse(Files.exists(keyFile), "no new key was created");
    }

    @Test
    void freshSetupCreatesAKeyAndAnExistingKeyIsNeverReplaced() throws Exception {
        Path docs = root.resolve("store/id-documents"); // does not exist yet: genuinely fresh
        Path keyFile = root.resolve("store/keys/document.key");
        new DocumentCipher(true, "", keyFile.toString(), docs.toString());
        byte[] original = Files.readAllBytes(keyFile);
        Files.createDirectories(docs);
        Files.write(docs.resolve("plain.pdf"), pdf); // only unencrypted files: still fine to start
        for (int i = 0; i < 3; i++) new DocumentCipher(true, "", keyFile.toString(), docs.toString());
        assertArrayEquals(original, Files.readAllBytes(keyFile), "existing key untouched after restarts");
    }
}
