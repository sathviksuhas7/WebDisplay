package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.service.security.upload.UploadIncidentRecorder;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.List;

/**
 * Admin view of refused uploads: the full incident reports (what was found,
 * where, evidence, who, from which IP). The quarantined files themselves are
 * never served over the web; use QuarantineTool on the server to analyse them.
 */
@RestController
@RequestMapping("/api/admin/upload-incidents")
public class AdminUploadIncidentController {

    private final UploadIncidentRecorder recorder;

    public AdminUploadIncidentController(UploadIncidentRecorder recorder) {
        this.recorder = recorder;
    }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> list(@RequestParam(defaultValue = "100") int limit, HttpSession session)
            throws IOException {
        if (!isAdmin(session)) return ResponseEntity.status(HttpStatus.FORBIDDEN).body("{\"message\":\"Admins only\"}");
        List<String> reports = recorder.latestReports(Math.max(1, Math.min(limit, 500)));
        return ResponseEntity.ok("[" + String.join(",", reports) + "]");
    }

    @GetMapping(value = "/{reference}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> one(@PathVariable String reference, HttpSession session) throws IOException {
        if (!isAdmin(session)) return ResponseEntity.status(HttpStatus.FORBIDDEN).body("{\"message\":\"Admins only\"}");
        return recorder.report(reference)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body("{\"message\":\"Not found\"}"));
    }

    private static boolean isAdmin(HttpSession session) {
        return session.getAttribute("loggedInUser") instanceof User user && user.getRole() == Role.ADMIN;
    }
}
