package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.dto.Base64ValidationRequest;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.service.security.DocumentSecurityService;
import com.epdcl.webdisplay.service.security.DocumentSecurityService.Outcome;
import com.epdcl.webdisplay.service.security.upload.UploadFinding;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SECURITY TEST ENDPOINTS (staff only, disabled unless
 * app.document.security-test.enabled=true - set in the dev profile).
 *
 * Runs a file through exactly the same checks as real uploads but stores
 * nothing and creates no account. Unlike real uploads, the answer lists every
 * finding, so you can see precisely why a test file was blocked.
 * Refused files are still recorded as incidents (audit + quarantine).
 */
@RestController
@RequestMapping("/api/id-documents/test")
public class DocumentBase64TestController {

    private final DocumentSecurityService documentSecurityService;
    private final boolean enabled;

    public DocumentBase64TestController(
            DocumentSecurityService documentSecurityService,
            @Value("${app.document.security-test.enabled:false}") boolean enabled) {
        this.documentSecurityService = documentSecurityService;
        this.enabled = enabled;
    }

    /** Multipart upload, exactly like the real upload forms (file name is checked too). */
    @PostMapping("/upload-validation")
    public ResponseEntity<Map<String, Object>> validateUpload(
            @RequestParam("file") MultipartFile file,
            HttpSession session) throws IOException {

        ResponseEntity<Map<String, Object>> denied = guard(session);
        if (denied != null) return denied;
        Outcome outcome = documentSecurityService.evaluate(
                file.getBytes(), file.getOriginalFilename() == null ? "" : file.getOriginalFilename(),
                file.getContentType());
        return respond(outcome);
    }

    /** Base64 JSON body: {"image": "<base64 or data: URL>"}. */
    @PostMapping("/base64-validation")
    public ResponseEntity<Map<String, Object>> validateBase64(
            @RequestBody Base64ValidationRequest request,
            HttpSession session) {

        ResponseEntity<Map<String, Object>> denied = guard(session);
        if (denied != null) return denied;
        return respond(documentSecurityService.evaluateBase64(request.image()));
    }

    private ResponseEntity<Map<String, Object>> guard(HttpSession session) {
        if (!enabled) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                    "status", "DISABLED",
                    "message", "Security test endpoints are disabled (app.document.security-test.enabled=false)."));
        }
        if (!(session.getAttribute("loggedInUser") instanceof User user) || user.getRole() != Role.EMPLOYEE) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "status", "ACCESS_DENIED", "message", "Only employees can use this test endpoint."));
        }
        return null;
    }

    private static ResponseEntity<Map<String, Object>> respond(Outcome outcome) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (outcome.isAccepted()) {
            body.put("status", "ACCEPTED");
            body.put("contentType", outcome.accepted().contentType());
            body.put("storedSizeBytes", outcome.accepted().bytes().length);
        } else {
            body.put("status", "BLOCKED");
            body.put("reference", outcome.reference());
            body.put("verdict", outcome.report() == null ? "LOCKED_OUT" : outcome.report().verdict().name());
            body.put("messageShownToUser", outcome.message());
        }
        if (outcome.report() != null) {
            body.put("actualType", outcome.report().actualType());
            body.put("sha256", outcome.report().sha256());
            body.put("antivirus", outcome.report().antivirusResult());
            List<Map<String, Object>> findings = new ArrayList<>();
            for (UploadFinding f : outcome.report().findings()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", f.code());
                m.put("level", f.level().name());
                m.put("blocking", f.blocking());
                m.put("title", f.title());
                m.put("detail", f.detail());
                m.put("evidence", f.evidence());
                findings.add(m);
            }
            body.put("findings", findings);
        }
        return outcome.isAccepted() ? ResponseEntity.ok(body) : ResponseEntity.badRequest().body(body);
    }
}
