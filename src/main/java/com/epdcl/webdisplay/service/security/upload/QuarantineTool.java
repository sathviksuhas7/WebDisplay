package com.epdcl.webdisplay.service.security.upload;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;

/**
 * Decrypts a quarantined upload for analysis. Uses only the JDK, so it runs
 * directly from the source file without building the app:
 *
 *   java src/main/java/com/epdcl/webdisplay/service/security/upload/QuarantineTool.java \
 *        ~/webdisplay-secure-storage/quarantine UPL-20261125-101530-A1B2C3 /tmp/analysis/sample.bin
 *
 * Analyse the output only on an isolated machine and never open or run it.
 * Uses the key in QUARANTINE_KEY (Base64) if set, otherwise quarantine.key in the folder.
 */
public final class QuarantineTool {

    private QuarantineTool() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            System.err.println("Usage: QuarantineTool <quarantine-dir> <UPL-reference> <output-file>");
            System.exit(2);
        }
        Path dir = Path.of(args[0]);
        String reference = args[1];
        if (!reference.matches("UPL-\\d{8}-\\d{6}-[0-9A-F]{6}")) {
            System.err.println("Invalid reference.");
            System.exit(2);
        }
        String keyText = System.getenv("QUARANTINE_KEY");
        if (keyText == null || keyText.isBlank()) {
            keyText = Files.readString(dir.resolve("quarantine.key"), StandardCharsets.US_ASCII);
        }
        byte[] key = Base64.getDecoder().decode(keyText.trim());
        byte[] blob = Files.readAllBytes(dir.resolve(reference + ".sample.enc"));
        if (blob.length < 16 + 12 || !new String(blob, 0, 4, StandardCharsets.US_ASCII).equals("WDQ1")) {
            throw new IllegalStateException("Not a WebDisplay quarantine file.");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(128, Arrays.copyOfRange(blob, 4, 16)));
        byte[] plain = cipher.doFinal(blob, 16, blob.length - 16);
        Files.write(Path.of(args[2]), plain);
        System.out.println("Decrypted " + plain.length + " bytes to " + args[2]
                + " - analyse on an isolated machine; do not open or execute it.");
    }
}
