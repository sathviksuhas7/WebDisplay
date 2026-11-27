package com.epdcl.webdisplay.service.security.transfer;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.Account;
import com.epdcl.webdisplay.entity.TransferReview;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.AccountRepository;
import com.epdcl.webdisplay.repo.AuditLogRepository;
import com.epdcl.webdisplay.repo.TransferReviewRepository;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Bank manager work queue: transfers flagged by the risk rules, and accounts
 * whose outgoing transfers are frozen.
 *
 *   CLEAR     - the transfer looks fine; closes the review.
 *   ESCALATE  - suspicious; closes the review AND freezes outgoing transfers on
 *               the sender's account until a manager restores them.
 */
@Service
public class TransferReviewService {

    private static final org.apache.logging.log4j.Logger log =
            org.apache.logging.log4j.LogManager.getLogger("TRANSFER_SECURITY");

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a", Locale.ENGLISH);

    private final TransferReviewRepository reviews;
    private final AccountRepository accounts;
    private final AuditService audit;
    private final AuditLogRepository auditLogs;

    public TransferReviewService(TransferReviewRepository reviews, AccountRepository accounts, AuditService audit,
                                 AuditLogRepository auditLogs) {
        this.reviews = reviews;
        this.accounts = accounts;
        this.audit = audit;
        this.auditLogs = auditLogs;
    }

    /** Transfers refused in the last 24 hours (limits, frozen, funds, wrong codes): no money moved. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> refusedAttempts() {
        return auditLogs.findTop100ByActionInAndCreatedAtAfterOrderByCreatedAtDesc(
                        List.of("TRANSFER_REFUSED", "TRANSFER_OTP_FAILED"), LocalDateTime.now().minusHours(24))
                .stream().map(a -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("when", a.getCreatedAt() == null ? "-" : a.getCreatedAt().format(WHEN));
                    m.put("customer", a.getUsername());
                    m.put("kind", "TRANSFER_OTP_FAILED".equals(a.getAction()) ? "Wrong one-time code" : "Transfer refused");
                    m.put("details", a.getDetails());
                    m.put("ip", a.getIpAddress() == null ? "-" : a.getIpAddress());
                    return m;
                }).toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> queue(boolean open) {
        List<TransferReview> list = open
                ? reviews.findTop100ByStatusOrderByCreatedAtDesc("OPEN")
                : reviews.findTop100ByStatusNotOrderByReviewedAtDesc("OPEN");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("openCount", reviews.countByStatus("OPEN"));
        out.put("reviews", list.stream().map(TransferReviewService::toMap).toList());
        return out;
    }

    @Transactional
    public Map<String, Object> decide(Long reviewId, boolean escalate, String note, User manager, HttpServletRequest request) {
        String cleanNote = note == null ? "" : note.trim();
        if (cleanNote.length() < 5) {
            throw new IllegalArgumentException("Please write a short note (at least 5 characters) explaining your decision.");
        }
        if (cleanNote.length() > 500) {
            cleanNote = cleanNote.substring(0, 500);
        }
        TransferReview r = reviews.findForUpdate(reviewId)
                .orElseThrow(() -> new IllegalArgumentException("Review not found."));
        if (!"OPEN".equals(r.getStatus())) {
            throw new IllegalArgumentException("This review was already closed by " + r.getReviewedBy() + ".");
        }
        r.setStatus(escalate ? "ESCALATED" : "CLEARED");
        r.setReviewedBy(manager.getUsername());
        r.setReviewNote(cleanNote);
        r.setReviewedAt(LocalDateTime.now());
        reviews.save(r);

        int frozen = 0;
        if (escalate) {
            frozen = accounts.freeze(r.getSenderAccountId(),
                    "under review after transfer " + r.getReferenceNumber(), LocalDateTime.now());
        }
        audit.recordActivity(manager, escalate ? "TRANSFER_REVIEW_ESCALATED" : "TRANSFER_REVIEW_CLEARED",
                "Review #" + r.getId() + " of transfer " + r.getReferenceNumber() + " (" + r.getAmount().toPlainString()
                        + " from " + r.getSenderAccountNumber() + "): " + cleanNote
                        + (frozen > 0 ? " | outgoing transfers frozen on the sender's account" : ""), request);
        return toMap(r);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> frozenAccounts() {
        return accounts.findByTransfersFrozenTrueOrderByFrozenAtDesc().stream().map(a -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("accountId", a.getId());
            m.put("accountNumber", a.getAccountNumber());
            m.put("accountHolderName", a.getAccountHolderName());
            m.put("reason", a.getFrozenReason());
            m.put("frozenAt", a.getFrozenAt() == null ? "-" : a.getFrozenAt().format(WHEN));
            return m;
        }).toList();
    }

    /**
     * Restores outgoing transfers. Identified by account NUMBER (what the manager
     * sees) and done with a targeted UPDATE, without loading the account entity.
     */
    @Transactional
    public void unfreeze(String accountNumber, String note, User manager, HttpServletRequest request) {
        String cleanNote = note == null ? "" : note.trim();
        if (cleanNote.length() < 5) {
            throw new IllegalArgumentException("Please note how the customer was verified (at least 5 characters).");
        }
        if (cleanNote.length() > 500) {
            cleanNote = cleanNote.substring(0, 500);
        }
        String number = accountNumber == null ? "" : accountNumber.trim();
        Long accountId = number.isEmpty() ? null : accounts.findIdByAccountNumber(number).orElse(null);
        if (accountId == null) {
            log.warn("UNFREEZE_ACCOUNT_NOT_FOUND accountNumber='{}' manager={}", number, manager.getUsername());
            throw new IllegalArgumentException("No account with number " + number + " was found.");
        }
        if (accounts.unfreeze(accountId) == 0) {
            throw new IllegalArgumentException("Outgoing transfers on account " + number
                    + " are not frozen (perhaps another manager already restored them). Refresh the list.");
        }
        audit.recordActivity(manager, "TRANSFERS_UNFROZEN",
                "Outgoing transfers restored on account " + number + ": " + cleanNote, request);
    }

    static Map<String, Object> toMap(TransferReview r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("referenceNumber", r.getReferenceNumber());
        m.put("createdAt", r.getCreatedAt() == null ? "-" : r.getCreatedAt().format(WHEN));
        m.put("senderAccountNumber", r.getSenderAccountNumber());
        m.put("senderName", r.getSenderName());
        m.put("recipientAccountNumber", r.getRecipientAccountNumber());
        m.put("recipientName", r.getRecipientName());
        m.put("amount", r.getAmount());
        m.put("riskScore", r.getRiskScore());
        m.put("reasons", r.getReasons() == null ? List.of() : List.of(r.getReasons().split(" \\| ")));
        m.put("otpVerified", r.isOtpVerified());
        m.put("status", r.getStatus());
        m.put("reviewedBy", r.getReviewedBy());
        m.put("reviewNote", r.getReviewNote());
        m.put("reviewedAt", r.getReviewedAt() == null ? null : r.getReviewedAt().format(WHEN));
        return m;
    }
}
