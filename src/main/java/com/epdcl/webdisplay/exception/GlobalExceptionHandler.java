package com.epdcl.webdisplay.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.server.ResponseStatusException;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.time.LocalDateTime;

@ControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger uploadLog = LoggerFactory.getLogger("UPLOAD_SECURITY");

    private final AuditService auditService;

    public GlobalExceptionHandler(AuditService auditService) {
        this.auditService = auditService;
    }

    /**
     * Files over the multipart limit are refused by Spring before any upload
     * code runs, so they are recorded here (with the real request size).
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorDetails> handleUploadTooLarge(
            MaxUploadSizeExceededException exception,
            HttpServletRequest request,
            WebRequest webRequest) {

        User user = null;
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute("loggedInUser") instanceof User u) {
            user = u;
        }
        long size = request.getContentLengthLong();
        String details = "Upload refused before inspection: request of " + (size < 0 ? "unknown size" : size + " bytes")
                + " to " + request.getRequestURI() + " exceeds the 5 MB limit (" + exception.getMessage() + ").";
        uploadLog.info("UPLOAD_SECURITY_EVENT verdict=INVALID action=UPLOAD_REJECTED_TOO_LARGE user={} ip={} path={} size={}",
                user == null ? "anonymous" : user.getUsername(), request.getRemoteAddr(), request.getRequestURI(), size);
        try {
            auditService.recordSecurityEvent(user, "UPLOAD_REJECTED_TOO_LARGE", details, request);
        } catch (RuntimeException ex) {
            uploadLog.error("Could not audit oversized upload: {}", ex.toString());
        }
        return new ResponseEntity<>(
                new ErrorDetails(LocalDateTime.now(),
                        "The file is larger than 5 MB. Please upload a smaller scan or photo.",
                        webRequest.getDescription(false), "FILE_TOO_LARGE"),
                HttpStatus.PAYLOAD_TOO_LARGE);
    }

    // Transfer refused for a business or security reason (limit, frozen, wrong code ...).
    @ExceptionHandler(TransferException.class)
    public ResponseEntity<ErrorDetails> handleTransferException(
            TransferException exception,
            WebRequest webRequest) {
        return new ResponseEntity<>(
                new ErrorDetails(LocalDateTime.now(), exception.getMessage(),
                        webRequest.getDescription(false), exception.getCode()),
                exception.getStatus());
    }

    // Two operations changed the same account at the same moment; the second
    // one is refused instead of overwriting the first (see Account.version).
    @ExceptionHandler(org.springframework.dao.OptimisticLockingFailureException.class)
    public ResponseEntity<ErrorDetails> handleConcurrentChange(
            org.springframework.dao.OptimisticLockingFailureException exception,
            WebRequest webRequest) {
        return new ResponseEntity<>(
                new ErrorDetails(LocalDateTime.now(),
                        "This record was changed by another operation at the same time. Please refresh and try again.",
                        webRequest.getDescription(false), "CONCURRENT_CHANGE"),
                HttpStatus.CONFLICT);
    }

    // An invalid amount (zero, negative, more than 2 decimals, not a number) is a
    // problem with the user's input: 400 INVALID_AMOUNT, not "account not found".
    // Spring picks this handler over the AccountException one because it is more specific.
    @ExceptionHandler(InvalidAmountException.class)
    public ResponseEntity<ErrorDetails> handleInvalidAmount(
            InvalidAmountException exception,
            WebRequest webRequest) {
        return new ResponseEntity<>(
                new ErrorDetails(LocalDateTime.now(), exception.getMessage(),
                        webRequest.getDescription(false), "INVALID_AMOUNT"),
                HttpStatus.BAD_REQUEST);
    }

    // A "Please wait before requesting another OTP" answer: 429 with Retry-After,
    // so it is not reported as a server error (500).
    @ExceptionHandler(OtpCooldownException.class)
    public ResponseEntity<ErrorDetails> handleOtpCooldown(
            OtpCooldownException exception,
            WebRequest webRequest) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", String.valueOf(exception.getRetryAfterSeconds()))
                .body(new ErrorDetails(LocalDateTime.now(), exception.getMessage(),
                        webRequest.getDescription(false), "OTP_RESEND_COOLDOWN"));
    }

    // Handle AccountException
    @ExceptionHandler(AccountException.class)
    public ResponseEntity<ErrorDetails> handleAccountException(
            AccountException exception,
            WebRequest webRequest) {

        ErrorDetails errorDetails = new ErrorDetails(
                LocalDateTime.now(),
                exception.getMessage(),
                webRequest.getDescription(false),
                "ACCOUNT_NOT_FOUND"
        );

        return new ResponseEntity<>(
                errorDetails,
                HttpStatus.NOT_FOUND
        );
    }

    // Handle missing resources (404)
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorDetails> handleNoResourceFoundException(
            NoResourceFoundException exception,
            WebRequest webRequest) {

        ErrorDetails errorDetails = new ErrorDetails(
                LocalDateTime.now(),
                exception.getMessage(),
                webRequest.getDescription(false),
                "RESOURCE_NOT_FOUND"
        );

        return new ResponseEntity<>(
                errorDetails,
                HttpStatus.NOT_FOUND
        );
    }

    // Validation problems (bad upload, invalid theme, etc.) are the user's
    // input, not a server crash: answer 400 with the readable message.
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorDetails> handleIllegalArgument(
            IllegalArgumentException exception,
            WebRequest webRequest) {

        return new ResponseEntity<>(
                new ErrorDetails(LocalDateTime.now(), exception.getMessage(),
                        webRequest.getDescription(false), "INVALID_REQUEST"),
                HttpStatus.BAD_REQUEST);
    }

    // Keep the status chosen by controllers (401, 403, ...) instead of turning it into 500.
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ErrorDetails> handleResponseStatus(
            ResponseStatusException exception,
            WebRequest webRequest) {

        return new ResponseEntity<>(
                new ErrorDetails(LocalDateTime.now(), exception.getReason(),
                        webRequest.getDescription(false), "REQUEST_REJECTED"),
                exception.getStatusCode());
    }

    // Handle generic exceptions (500)
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorDetails> handleGenericException(
            Exception exception,
            WebRequest webRequest) {

        ErrorDetails errorDetails = new ErrorDetails(
                LocalDateTime.now(),
                exception.getMessage(),
                webRequest.getDescription(false),
                "INTERNAL_SERVER_ERROR"
        );

        return new ResponseEntity<>(
                errorDetails,
                HttpStatus.INTERNAL_SERVER_ERROR
        );
    }
}