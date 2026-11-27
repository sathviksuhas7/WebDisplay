package com.epdcl.webdisplay.service.security.transfer;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.Account;
import com.epdcl.webdisplay.entity.TransferReview;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.AccountRepository;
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

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a", Locale.ENGLISH);

    private final TransferReviewRepository reviews;
    private final AccountRepository accounts;
    private final AuditService audit;

    public TransferReviewService(TransferReviewRepository reviews, AccountRepository accounts, AuditService audit) {
        this.reviews = reviews;
        this.accounts = accounts;
        this.audit = audit;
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

    @Transactional
    public void unfreeze(Long accountId, String note, User manager, HttpServletRequest request) {
        String cleanNote = note == null ? "" : note.trim();
        if (cleanNote.length() < 5) {
            throw new IllegalArgumentException("Please note how the customer was verified (at least 5 characters).");
        }
        if (cleanNote.length() > 500) {
            cleanNote = cleanNote.substring(0, 500);
        }
        Account account = accounts.findById(accountId)
                .orElseThrow(() -> new IllegalArgumentException("Account not found."));
        if (accounts.unfreeze(accountId) == 0) {
            throw new IllegalArgumentException("Outgoing transfers on this account are not frozen.");
        }
        audit.recordActivity(manager, "TRANSFERS_UNFROZEN",
                "Outgoing transfers restored on account " + account.getAccountNumber() + ": " + cleanNote, request);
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
