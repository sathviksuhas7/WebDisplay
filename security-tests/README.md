# Upload security test kit

43 files that look like ordinary KYC documents (Aadhaar scans, bills, photos) but
use the tricks attackers use to get code onto a server. **All payloads are harmless**:
the scripts only `echo` a message and the PDF JavaScript only shows an alert box.
Two files contain the industry-standard **EICAR antivirus test string**, which is not
malware but which antivirus tools (including the one on your Mac) may flag. That is expected.

| # | Looks like | Really is | Expected |
|---|---|---|---|
| 01 | `Aadhaar_Card_Scan.pdf` | Shell script renamed to .pdf | Blocked - `DISGUISED_FILE` |
| 02 | `Passport_Photo.jpg` | Real photo + shell script appended after the image end | Blocked - `HIDDEN_DATA_AFTER_END` |
| 03 | `PAN_Card.png` | PHP web-shell code in the PNG text metadata | Blocked - `WEB_SHELL_CONTENT` |
| 04 | `Electricity_Bill.pdf` | PDF running JavaScript when opened | Blocked - `PDF_JAVASCRIPT` |
| 05 | `Bank_Statement.pdf` | PDF that tries to start `cmd.exe` | Blocked - `PDF_LAUNCH_ACTION` |
| 06 | `Rent_Agreement.pdf` | PDF with a hidden attached `.sh` script | Blocked - `PDF_EMBEDDED_PROGRAM` |
| 07 | `Voter_ID.jpg` | Windows .exe header | Blocked - `DISGUISED_FILE` |
| 08 | `Driving_Licence.pdf` | Linux ELF executable header | Blocked - `DISGUISED_FILE` |
| 09 | `Selfie_With_ID.jpg` | Photo + ZIP of scripts (JPEG/ZIP polyglot) | Blocked - `HIDDEN_ARCHIVE` |
| 10 | `Aadhaar_Back.jpg` | JSP web-shell in the JPEG comment | Blocked - `WEB_SHELL_CONTENT` |
| 11 | `ID_Proof.pdf` | Shell script on top of a real PDF (opens in PDF readers) | Blocked - `POLYGLOT_PREFIX` |
| 12 | `Photo_hs.jpg` (as displayed) | Real name `Photo_<RLO>gpj.sh` - Unicode right-to-left trick | Blocked - `FILENAME_UNICODE_SPOOFING` |
| 13 | `Utility_Bill.pdf` | PDF JavaScript with the keyword hex-escaped (`/J#61vaScript`) | Blocked - `PDF_OBFUSCATED_KEYWORD` |
| 14 | `Address_Proof.pdf` | EICAR antivirus test file | Blocked - `MALWARE_SIGNATURE` (needs ClamAV) + `DISGUISED_FILE` |
| 15 | `Signature.png` | PNG + HTML/JS page appended | Blocked - `HIDDEN_DATA_AFTER_END` |
| 16 | `Form16.pdf` | PDF sending data to an outside server | Blocked - `PDF_SUBMIT_FORM` |
| 17 | `Application_Form.pdf` | Dynamic XFA form | Blocked - `PDF_XFA_FORM` |
| 18 | `id_card.php.jpg` | Real photo, double extension | Blocked - `FILENAME_DOUBLE_EXTENSION` |
| 19 | `Scan.png` | 30000x30000-pixel decompression bomb | Blocked - `DECOMPRESSION_BOMB` |
| 20 | `KYC_Details.pdf` | Log4Shell `${jndi:...}` in the PDF title | Blocked - `INJECTION_PAYLOAD` |
| 21 | `../../../../opt/tomcat/webapps/ROOT/photo.png` | Path traversal in the name | Blocked - `FILENAME_PATH_TRAVERSAL` |
| 22 | `<img src=x onerror=alert(1)>.jpg` | XSS in the name (targets staff screens) | Blocked - `FILENAME_INJECTION` |
| 23 | `Salary_Slip.pdf` | Real PDF, request altered to `text/x-shellscript` | Blocked - `CONTENT_TYPE_TAMPERED` |
| 24 | `Payslip.pdf` | Shell commands without a `#!` line | Blocked - `DISGUISED_FILE` |
| 25 | `Tax_Receipt.pdf` | JavaScript left in an older PDF revision | Blocked - `PDF_JAVASCRIPT` |
| 26 | `Payment_Receipt.png` | HTML page | Blocked - `DISGUISED_FILE` |
| 27 | `Logo.png` | SVG with script | Blocked - `DISGUISED_FILE` |
| 28 | `Loan_Sanction_Letter.pdf` | `javascript:` link inside the PDF | Blocked - `PDF_DANGEROUS_LINK` |
| 29 | `Statement.pdf` | Truncated PDF (not an attack) | Rejected - `DAMAGED_PDF` (INVALID) |
| 30 | `Aadhaar_Front.jpg` | Shell script Base64-encoded inside the XMP metadata | Blocked - `ENCODED_PAYLOAD` |
| 31 | `20261125_101531.jpg` | Hidden data disguised as Samsung camera data | Blocked - `HIDDEN_DATA_AFTER_END` |
| 32 | `Property_Tax.pdf` | EICAR inside a compressed PDF attachment | Blocked - `PDF_EMBEDDED_FILE` (+ `MALWARE_IN_ATTACHMENT` with ClamAV) |
| 33 | `Water_Bill.pdf` | JavaScript that runs when page 1 is shown | Blocked - `PDF_JAVASCRIPT` |
| 34 | `Gas_Bill.pdf` | PDF nested 3000 levels deep (parser crash) | Blocked - `PDF_TOO_COMPLEX` |
| c01-c09 | Normal PDFs, photos, phone photos with EXIF/XMP, padding, preview images, Samsung data, web links | Genuine | **Accepted** |

## Run against the running app

```bash
# 1. ClamAV running (brew install clamav; configure; start clamd)
# 2. Start the app with the dev profile (turns on the staff test endpoint)
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev
# 3. In another terminal (asks for the employee password)
chmod +x security-tests/run-upload-tests.sh
./security-tests/run-upload-tests.sh http://localhost:8080 <employee-username>
```

Each line shows PASS/FAIL, the verdict, the exact reason codes and the incident
reference. Then open **Admin dashboard -> Upload Security** to see the full reports.
Logging in through the script ends that employee's browser session.

The test endpoint (`/api/id-documents/test/upload-validation`) runs the same checks as
the real forms but stores nothing. It is **off** unless
`app.document.security-test.enabled=true` (only set in `application-dev.properties`).

## Run without the app

`./mvnw test` runs `UploadSecurityAttackTest`, which sends every sample through the
real security code with a built-in fake ClamAV (no antivirus or database needed).

## Regenerate the samples

```bash
./mvnw -q dependency:build-classpath -Dmdep.outputFile=/tmp/cp.txt
java -cp "$(cat /tmp/cp.txt)" security-tests/generator/GenerateUploadAttackSamples.java security-tests/upload-attack-samples
```
