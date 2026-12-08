package com.epdcl.webdisplay.service.security.upload;

import org.springframework.core.io.ByteArrayResource;

/** A document read (and decrypted) into memory, keeping its file name for the response headers. */
public class DecryptedDocument extends ByteArrayResource {

    private final String filename;

    public DecryptedDocument(byte[] content, String filename) {
        super(content, "decrypted document " + filename);
        this.filename = filename;
    }

    @Override
    public String getFilename() {
        return filename;
    }
}
