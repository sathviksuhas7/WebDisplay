package com.epdcl.webdisplay.service.security.upload;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Minimal ClamAV (clamd) INSTREAM client.
 *
 * Returns the exact signature name on detection (e.g. "Eicar-Test-Signature",
 * "Unix.Trojan.Mirai-7100807-0") so incidents say WHAT was found.
 */
public class ClamAvClient {

    public record Result(boolean infected, String signature, String rawResponse) { }

    /** Thrown when the scanner cannot give a clear answer (never treated as "clean"). */
    public static class ScannerUnavailableException extends Exception {
        public ScannerUnavailableException(String message, Throwable cause) { super(message, cause); }
    }

    private static final int CHUNK = 64 * 1024;
    private static final int MAX_RESPONSE = 8192;

    private final String host;
    private final int port;
    private final int timeoutMs;

    public ClamAvClient(String host, int port, int timeoutMs) {
        this.host = host;
        this.port = port;
        this.timeoutMs = timeoutMs;
    }

    public Result scan(byte[] bytes) throws ScannerUnavailableException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);

            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            for (int offset = 0; offset < bytes.length; offset += CHUNK) {
                int len = Math.min(CHUNK, bytes.length - offset);
                out.writeInt(len);
                out.write(bytes, offset, len);
            }
            out.writeInt(0);
            out.flush();

            InputStream in = socket.getInputStream();
            ByteArrayOutputStream response = new ByteArrayOutputStream();
            int value;
            while ((value = in.read()) != -1 && value != 0) {
                if (response.size() >= MAX_RESPONSE) {
                    throw new ScannerUnavailableException("Antivirus response too large.", null);
                }
                response.write(value);
            }
            String result = response.toString(StandardCharsets.UTF_8).trim();

            if (result.endsWith("FOUND")) {
                // Format: "stream: <Signature-Name> FOUND"
                String signature = result.replaceFirst("^stream:\\s*", "").replaceFirst("\\s*FOUND$", "").trim();
                return new Result(true, signature, result);
            }
            if (result.endsWith("OK")) {
                return new Result(false, null, result);
            }
            throw new ScannerUnavailableException("Inconclusive antivirus result: " + result, null);
        } catch (IOException ex) {
            throw new ScannerUnavailableException("Antivirus scanner unreachable at " + host + ":" + port + ": "
                    + ex.getMessage(), ex);
        }
    }
}
