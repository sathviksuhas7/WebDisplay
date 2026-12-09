# Document upload security

Applies to every upload: ID documents (account opening and re-upload), address
proofs, and the Base64 path. Code: `service/security/DocumentSecurityService.java`
and `service/security/upload/`.

## What happens to every file

Clean or not, every file goes through the same steps:

1. **File name.** Path traversal (`../`), hidden control characters, NUL bytes,
   invisible right-to-left characters (`photo_‮gpj.sh`), HTML/script/Log4Shell/SQL in
   the name, double extensions (`id.php.jpg`), trailing dots/spaces, Windows device
   names, and anything other than `.pdf .jpg .jpeg .png`.
2. **What the file really is.** It is identified from its bytes, never from its name.
   A shell script, EXE, ELF, Mach-O, Java class, PHP/JSP page, HTML, SVG, archive or
   text file named like a document is reported as a disguised file, including what it
   really is.
3. **Programs hidden anywhere.** It looks for executable headers (ELF/PE/Mach-O) at any
   position, plus ZIP/RAR/7z archives glued into images or PDFs (polyglots).
4. **Script / web shell / injection text in every non-pixel part.** This covers JPEG
   metadata and comments, PNG text chunks (including compressed ones), PDF strings,
   decoded PDF streams, PDF attachments, and data after the end of an image. It also
   catches Base64-encoded payloads, which are decoded and checked.
5. **Format structure.**
   - **JPEG:** markers walked to the real end. Data after the end is refused, unless it
     is padding, an extra preview image, or valid Samsung / motion-photo data.
   - **PNG:** every chunk checksum verified, and data after IEND refused.
   - **PDF:** every object parsed, including old revisions. JavaScript, Launch,
     SubmitForm, ImportData, GoToR/E, attachments, multimedia/3D, XFA, `javascript:`
     and `file:` links, and hex-obfuscated keywords are all refused. Data after `%%EOF`
     is refused.
   - **Limits:** pages, pixels, objects, nesting depth, and decompressed size (against
     decompression bombs).
6. **Antivirus (ClamAV).** Runs on the original file and on every attachment found
   inside it. The signature name is recorded. If ClamAV does not answer, the upload is
   refused.
7. **Decision.** Any problem means the upload is **refused**. Nothing harmful is
   "cleaned and accepted".
8. **Only a file with no problems** is re-created (images re-encoded; PDF links and
   metadata removed), checked again, scanned again, and stored.

## What you get when a file is refused

| Where | What |
|---|---|
| Uploader | A safe message with a reference (`UPL-20261125-101530-A1B2C3`). For attacks it does not say which check fired, so attackers learn nothing. For honest problems (too big, damaged, password-protected) it says what to fix. |
| Admin dashboard -> **Upload Security** | Every refusal: who, IP, browser/tool, file name, claimed vs real type, SHA-256, antivirus result, attachments, and each finding with its evidence. |
| Audit log | `UPLOAD_BLOCKED_MALICIOUS`, `UPLOAD_BLOCKED_SUSPICIOUS`, `UPLOAD_REJECTED_INVALID`, `UPLOAD_REJECTED_TOO_LARGE`, `UPLOAD_ABUSE_LOCKOUT`, with the reasons. Written in its own transaction, so it is kept even though the upload fails. |
| Application log / ELK | One `UPLOAD_SECURITY_EVENT` line per refusal (logger `UPLOAD_SECURITY`). MALICIOUS is logged at ERROR as `SECURITY ALERT`, so you can alert on it in Kibana. |
| Quarantine folder | `UPL-....json`: full report. `UPL-....sample.enc`: the original file, AES-256-GCM encrypted, so it can't be opened or run by accident. Owner-only permissions, outside the web root, never downloadable from the app. |

### Verdicts
- **MALICIOUS**: active content or a disguised program/script (e.g. a script named .pdf, PDF JavaScript, an EXE, malware).
- **SUSPICIOUS**: hiding or tampering with no proven payload (hidden data, altered request, XFA, double extension, bomb).
- **INVALID**: not an attack (wrong format, damaged, too large, password protected). The report is kept, but no sample.

### Lockout
3 malicious/suspicious uploads by the same user (or IP) within 60 minutes locks that
uploader out for 30 minutes (`UPLOAD_ABUSE_LOCKOUT`). This is in-memory, per server.

## Analysing a quarantined file

On an isolated machine only. Never open or run the output:

```bash
java src/main/java/com/epdcl/webdisplay/service/security/upload/QuarantineTool.java \
     ~/webdisplay-secure-storage/quarantine UPL-20261125-101530-A1B2C3 /tmp/analysis/sample.bin
```

## Settings (`application.properties`)

| Property | Default | |
|---|---|---|
| `app.document.quarantine.dir` / `DOCUMENT_QUARANTINE_DIR` | `~/webdisplay-secure-storage/quarantine` | Reports + encrypted samples |
| `app.document.quarantine.key` / `QUARANTINE_KEY` | auto-generated `quarantine.key` in the folder | 32-byte Base64 key. Back it up; set it explicitly in production |
| `app.document.quarantine.max-total-mb` | 1024 | Samples stop being stored past this (reports still written) |
| `app.document.lockout.threshold` / `window-minutes` / `duration-minutes` | 3 / 60 / 30 | Repeat-offender lockout |
| `app.document.security-test.enabled` | false (true in dev profile) | Staff test endpoint |

Downloaded documents are served with `X-Content-Type-Options: nosniff` and
`Cache-Control: no-store`, so a browser never treats a stored file as a web page and
never caches ID documents.
