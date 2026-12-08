package com.epdcl.webdisplay.service.security.trust;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.Account;
import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.TrustedApproval;
import com.epdcl.webdisplay.entity.TrustedPerson;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.repo.AccountRepository;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.repo.TrustedApprovalRepository;
import com.epdcl.webdisplay.repo.TrustedPersonRepository;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpService;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.http.HttpServletRequest;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * TrustCircle: a prototype inspired by RBI's proposed Trusted Person Mechanism
 * (draft directions of 23 Nov 2026, not final). Internal account-to-account
 * transfers ABOVE the customer's threshold need the trusted person's approval.
 *
 * Prototype limits (stated, not hidden): the trusted person must be a WebDisplay
 * customer; notification is in-app only (no SMS / e-mail); phone and e-mail are
 * not separately verified (the app has no verification flags); the approved ID
 * document is checked by bank staff, but its type (OVD) is not recorded by the app.
 *
 * LOCK ORDER (same as transfers and Scam Shield):
 *   customer row  ->  account rows  ->  relationship row  ->  approval row
 * The trusted person's decisions lock only the approval row.
 */
@Service
public class TrustCircleService {

    private static final Logger log = LogManager.getLogger("TRANSFER_SECURITY");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a", Locale.ENGLISH);
    private static final List<String> LIVE = List.of(TrustedPerson.INVITED, TrustedPerson.ACTIVE, TrustedPerson.STEPPED_DOWN);

    /** What the transfer must do for this customer right now. */
    public record Guard(String state, Long relationshipId, BigDecimal threshold, String trustedName) {
        public boolean protects() { return TrustedPerson.ACTIVE.equals(state); }
        public boolean blocks() { return TrustedPerson.STEPPED_DOWN.equals(state); }
        static Guard none() { return new Guard("NONE", null, null, null); }
    }

    @PersistenceContext
    private EntityManager em;

    private final TrustedPersonRepository people;
    private final TrustedApprovalRepository approvals;
    private final CustomerRepository customers;
    private final AccountRepository accounts;
    private final TransferOtpService otp;
    private final AuditService audit;
    private final boolean enabled;
    private final int coolingHours;
    private final int approvalMinutes;
    private final int unseenHours;
    private final int approvedValidMinutes;
    private final BigDecimal minThreshold;

    public TrustCircleService(TrustedPersonRepository people, TrustedApprovalRepository approvals,
                              CustomerRepository customers, AccountRepository accounts,
                              TransferOtpService otp, AuditService audit,
                              @Value("${app.trust-circle.enabled:true}") boolean enabled,
                              @Value("${app.trust-circle.cooling-hours:24}") int coolingHours,
                              @Value("${app.trust-circle.approval-minutes:60}") int approvalMinutes,
                              @Value("${app.trust-circle.unseen-expiry-hours:24}") int unseenHours,
                              @Value("${app.trust-circle.approved-valid-minutes:15}") int approvedValidMinutes,
                              @Value("${app.trust-circle.min-threshold:1000}") BigDecimal minThreshold) {
        if (coolingHours < 1 || approvalMinutes < 1 || unseenHours < 1 || approvedValidMinutes < 1
                || minThreshold.signum() <= 0) {
            throw new IllegalArgumentException("app.trust-circle.* settings must be positive");
        }
        this.people = people;
        this.approvals = approvals;
        this.customers = customers;
        this.accounts = accounts;
        this.otp = otp;
        this.audit = audit;
        this.enabled = enabled;
        this.coolingHours = coolingHours;
        this.approvalMinutes = approvalMinutes;
        this.unseenHours = unseenHours;
        this.approvedValidMinutes = approvedValidMinutes;
        this.minThreshold = minThreshold.setScale(2, RoundingMode.HALF_UP);
    }

    public boolean enabled() {
        return enabled;
    }

    // ================================================================ inside the transfer transaction

    /**
     * Called by the transfer AFTER the customer and account locks. Applies due
     * time-based changes, then says whether this customer's large transfers need
     * approval (ACTIVE), are blocked (STEPPED_DOWN) or are unaffected.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Guard guard(Long customerId) {
        if (!enabled || customerId == null) {
            return Guard.none();
        }
        LocalDateTime now = LocalDateTime.now();
        List<TrustedPerson> live = liveLocked(customerId, now);
        for (TrustedPerson r : live) {
            if (TrustedPerson.ACTIVE.equals(TrustCircleRules.effectiveState(r, now))) {
                return new Guard(TrustedPerson.ACTIVE, r.getId(), TrustCircleRules.effectiveThreshold(r, now),
                        firstName(r.getTrustedCustomerId()));
            }
        }
        for (TrustedPerson r : live) {
            if (TrustedPerson.STEPPED_DOWN.equals(TrustCircleRules.effectiveState(r, now))) {
                return new Guard(TrustedPerson.STEPPED_DOWN, r.getId(), TrustCircleRules.effectiveThreshold(r, now),
                        firstName(r.getTrustedCustomerId()));
            }
        }
        return Guard.none();
    }

    /** Uses up an APPROVED request for exactly this transfer (conditional UPDATE; exactly one row or false). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean consume(Long userId, String approvalId, Long relationshipId, String binding) {
        if (approvalId == null || approvalId.isBlank() || approvalId.length() > 36) {
            return false;
        }
        // Locked read by the unique id (same lock path as approve / reject / cancel), then the checks.
        TrustedApproval a = approvals.findForUpdate(approvalId.trim()).orElse(null);
        LocalDateTime now = LocalDateTime.now();
        if (a == null || !a.getUserId().equals(userId) || !a.getRelationshipId().equals(relationshipId)
                || !a.getBindingHash().equals(binding) || !TrustedApproval.APPROVED.equals(a.getStatus())
                || a.getUsedAt() != null || a.getApprovedUntil() == null || !a.getApprovedUntil().isAfter(now)) {
            return false;
        }
        a.setStatus(TrustedApproval.USED);
        a.setUsedAt(now);
        approvals.save(a);
        log.info("TRUSTED_APPROVAL_USED approval={} user={}", approvalId, userId);
        return true;
    }

    // ================================================================ approval request (own transaction)

    /**
     * Creates (or reuses) the approval request for one exact transfer. Called by
     * the controller AFTER the transfer transaction rolled back, so it is kept.
     * Lock order: customer row first, then the relationship rows.
     */
    @Transactional
    public Map<String, Object> request(User user, Long customerId, TrustedApprovalRequiredException e,
                                       HttpServletRequest httpRequest) {
        lockCustomer(customerId);
        LocalDateTime now = LocalDateTime.now();
        Guard g = guard(customerId);
        if (!g.protects() || !g.relationshipId().equals(e.getRelationshipId())) {
            throw new TransferException(HttpStatus.CONFLICT, "TRUST_CIRCLE_CHANGED",
                    "Your TrustCircle settings just changed. Please try the payment again.");
        }
        String binding = TrustCircleRules.binding(e.getSenderAccountId(), e.getRecipientAccountId(),
                e.getAmount(), e.getIdempotencyKey());
        TrustedApproval latest = approvals.findFirstByUserIdAndBindingHashOrderByIdDesc(user.getId(), binding)
                .filter(a -> a.getRelationshipId().equals(g.relationshipId()))
                .orElse(null);
        if (latest != null) {
            String s = refreshedStatus(latest, now);
            if (TrustedApproval.PENDING.equals(s) || TrustedApproval.APPROVED.equals(s)) {
                return senderView(latest, now, true);
            }
            if (TrustedApproval.REJECTED.equals(s)) {
                throw new TransferException(HttpStatus.CONFLICT, "TRUSTED_APPROVAL_REJECTED",
                        g.trustedName() + " declined this payment, so it was not sent. "
                                + "If you still want to pay, please start a new transfer.");
            }
            // EXPIRED or CANCELLED: a fresh request for the same transfer is allowed.
        }
        TrustedPerson rel = people.findById(g.relationshipId()).orElseThrow();
        TrustedApproval a = new TrustedApproval();
        a.setApprovalId(UUID.randomUUID().toString());
        a.setRelationshipId(rel.getId());
        a.setCustomerId(customerId);
        a.setUserId(user.getId());
        a.setTrustedUserId(rel.getTrustedUserId());
        a.setSenderAccountId(e.getSenderAccountId());
        a.setRecipientAccountId(e.getRecipientAccountId());
        a.setRecipientAccountNumber(e.getRecipientAccountNumber());
        a.setRecipientName(e.getRecipientName());
        a.setAmount(e.getAmount());
        a.setIdempotencyKey(e.getIdempotencyKey());
        a.setBindingHash(binding);
        a.setStatus(TrustedApproval.PENDING);
        a.setDeadlineAt(now.plusHours(unseenHours));     // replaced by notified + 60 min when first shown
        approvals.save(a);
        audit.recordActivity(user, "TRUSTED_APPROVAL_REQUESTED", "Asked " + g.trustedName() + " to approve "
                + rupees(a.getAmount()) + " to account " + mask(a.getRecipientAccountNumber()), httpRequest);
        log.info("TRUSTED_APPROVAL_REQUESTED approval={} customer={} amount={}", a.getApprovalId(), customerId, a.getAmount());
        return senderView(a, now, false);
    }

    /** The sender's view of one of their own requests (the page polls this). */
    @Transactional
    public Map<String, Object> status(User user, String approvalId) {
        TrustedApproval a = ownRequest(user, approvalId);
        return senderView(a, LocalDateTime.now(), true);
    }

    /** The sender cancels their own request (pending, or approved but not used yet). */
    @Transactional
    public Map<String, Object> cancel(User user, String approvalId, HttpServletRequest httpRequest) {
        // Locked read FIRST (no earlier unlocked load), so the status checked is the latest.
        String id = approvalId == null ? "" : approvalId.trim();
        TrustedApproval a = approvals.findForUpdate(id).filter(x -> x.getUserId().equals(user.getId()))
                .orElseThrow(this::requestNotFound);
        LocalDateTime now = LocalDateTime.now();
        String s = refreshedStatus(a, now);
        if (!TrustedApproval.PENDING.equals(s) && !TrustedApproval.APPROVED.equals(s)) {
            throw new TransferException(HttpStatus.CONFLICT, "TRUSTED_APPROVAL_CLOSED",
                    "This request is already " + s.toLowerCase(Locale.ROOT) + ".");
        }
        a.setStatus(TrustedApproval.CANCELLED);
        a.setDecidedAt(now);
        approvals.save(a);
        audit.recordActivity(user, "TRUSTED_APPROVAL_CANCELLED", "Cancelled the approval request for "
                + rupees(a.getAmount()) + " to account " + mask(a.getRecipientAccountNumber()), httpRequest);
        return senderView(a, now, true);
    }

    // ================================================================ trusted person: requests

    /**
     * Pending requests for the signed-in trusted person. This is the in-app
     * notification: returning a request here for the first time starts its
     * one-hour clock (set once; polling never resets it).
     */
    @Transactional
    public List<Map<String, Object>> requestsForMe(User me) {
        LocalDateTime now = LocalDateTime.now();
        for (String id : approvals.findIdsToNotify(me.getId(), now)) {
            // Locked read by the unique id; set once (notified_at IS NULL), never reset by polling.
            TrustedApproval a = approvals.findForUpdate(id).orElse(null);
            if (a != null && TrustedApproval.PENDING.equals(a.getStatus()) && a.getNotifiedAt() == null
                    && a.getDeadlineAt().isAfter(now)) {
                a.setNotifiedAt(now);
                a.setDeadlineAt(now.plusMinutes(approvalMinutes));
                approvals.save(a);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (TrustedApproval a : approvals.findByTrustedUserIdAndStatusOrderByIdAsc(me.getId(), TrustedApproval.PENDING)) {
            if (!TrustedApproval.PENDING.equals(refreshedStatus(a, now))) {
                continue;
            }
            TrustedPerson rel = people.findById(a.getRelationshipId()).orElse(null);
            if (rel == null || !TrustedPerson.ACTIVE.equals(TrustCircleRules.effectiveState(rel, now))) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("approvalId", a.getApprovalId());
            m.put("fromName", customerName(a.getCustomerId()));
            m.put("amount", a.getAmount());
            m.put("recipientName", a.getRecipientName());
            m.put("recipientAccount", mask(a.getRecipientAccountNumber()));
            m.put("requestedAt", a.getCreatedAt() == null ? "-" : a.getCreatedAt().format(WHEN));
            m.put("deadline", a.getDeadlineAt().format(WHEN));
            m.put("secondsLeft", secondsLeft(a.getDeadlineAt(), now));
            out.add(m);
        }
        return out;
    }

    /** Sends the trusted person a one-time code for approving one request (to THEIR phone on file). */
    @Transactional
    public Map<String, Object> sendApprovalCode(User me, String approvalId) {
        TrustedApproval a = myPendingRequest(me, approvalId, LocalDateTime.now());
        Customer mine = customers.findByUserId(me.getId()).orElseThrow(() ->
                new TransferException(HttpStatus.FORBIDDEN, "NOT_A_CUSTOMER", "Customers only."));
        TransferOtpService.Issued issued = otp.issueScoped(me.getId(), TrustCircleRules.otpBinding(a.getApprovalId()),
                mine.getPhone());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("challengeId", issued.challengeId());
        m.put("sentTo", issued.sentTo());
        m.put("expiresInSeconds", issued.expiresInSeconds());
        return m;
    }

    /** Approve with the trusted person's own code. The approval is usable until min(now + 15 min, the one-hour deadline). */
    @Transactional
    public Map<String, Object> approve(User me, String approvalId, String challengeId, String code,
                                       HttpServletRequest httpRequest) {
        String id = approvalId == null ? "" : approvalId.trim();
        String otpBinding = TrustCircleRules.otpBinding(id);
        otp.verify(me.getId(), challengeId, code, otpBinding);            // own transaction (counts wrong tries)
        TrustedApproval a = approvals.findForUpdate(id).orElseThrow(this::requestNotFound);
        LocalDateTime now = LocalDateTime.now();
        checkMyPending(me, a, now);
        otp.consume(me.getId(), challengeId, otpBinding);
        a.setStatus(TrustedApproval.APPROVED);
        a.setDecidedAt(now);
        a.setApprovedUntil(TrustCircleRules.approvedUntil(now, a.getDeadlineAt(), approvedValidMinutes));
        approvals.save(a);
        String what = rupees(a.getAmount()) + " to account " + mask(a.getRecipientAccountNumber());
        audit.recordActivity(me, "TRUSTED_APPROVAL_GIVEN", "Approved " + customerName(a.getCustomerId())
                + "'s payment of " + what, httpRequest);
        auditFor(a.getUserId(), "TRUSTED_APPROVAL_APPROVED", firstNameOfUser(me) + " approved your payment of " + what);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", TrustedApproval.APPROVED);
        m.put("message", "Approved. " + customerName(a.getCustomerId()) + " can now complete the payment.");
        return m;
    }

    @Transactional
    public Map<String, Object> reject(User me, String approvalId, HttpServletRequest httpRequest) {
        String id = approvalId == null ? "" : approvalId.trim();
        TrustedApproval a = approvals.findForUpdate(id).orElseThrow(this::requestNotFound);
        LocalDateTime now = LocalDateTime.now();
        checkMyPending(me, a, now);
        a.setStatus(TrustedApproval.REJECTED);
        a.setDecidedAt(now);
        approvals.save(a);
        String what = rupees(a.getAmount()) + " to account " + mask(a.getRecipientAccountNumber());
        audit.recordActivity(me, "TRUSTED_APPROVAL_DECLINED", "Declined " + customerName(a.getCustomerId())
                + "'s payment of " + what, httpRequest);
        auditFor(a.getUserId(), "TRUSTED_APPROVAL_REJECTED", firstNameOfUser(me) + " declined your payment of " + what
                + ". It was not sent.");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", TrustedApproval.REJECTED);
        m.put("message", "Declined. The payment will not be sent.");
        return m;
    }

    // ================================================================ customer: set up and change

    @Transactional
    public Map<String, Object> invite(User user, Customer me, String accountNumber, Object thresholdValue,
                                      HttpServletRequest httpRequest) {
        requireEnabled();
        BigDecimal threshold = threshold(thresholdValue);
        lockCustomer(me.getCustomerId());
        LocalDateTime now = LocalDateTime.now();
        for (TrustedPerson r : liveLocked(me.getCustomerId(), now)) {
            String st = TrustCircleRules.effectiveState(r, now);
            if (!TrustedPerson.STEPPED_DOWN.equals(st)) {
                throw new TransferException(HttpStatus.CONFLICT, "TRUST_CIRCLE_EXISTS",
                        "You already have a trusted person or a pending invitation. Remove it first.");
            }
        }
        String number = accountNumber == null ? "" : accountNumber.trim();
        Account acc = number.isEmpty() ? null : accounts.findByAccountNumber(number).orElse(null);
        Customer target = acc == null ? null : acc.getCustomer();
        if (target == null || !acc.isActive() || target.getUser() == null
                || target.getUser().getRole() != Role.CUSTOMER) {
            throw new TransferException(HttpStatus.NOT_FOUND, "TRUSTED_PERSON_NOT_FOUND",
                    "No active WebDisplay customer account has that number.");
        }
        if (target.getCustomerId().equals(me.getCustomerId())) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "TRUSTED_PERSON_SELF",
                    "You cannot be your own trusted person.");
        }
        checkEligible(me, target);
        TrustedPerson r = new TrustedPerson();
        r.setCustomerId(me.getCustomerId());
        r.setUserId(user.getId());
        r.setTrustedCustomerId(target.getCustomerId());
        r.setTrustedUserId(target.getUser().getId());
        r.setStatus(TrustedPerson.INVITED);
        r.setThreshold(threshold);
        people.save(r);
        audit.recordActivity(user, "TRUSTED_PERSON_INVITED", "Invited " + target.getCustomerName()
                + " as trusted person for payments above " + rupees(threshold), httpRequest);
        auditFor(target.getUser().getId(), "TRUSTED_PERSON_INVITATION_RECEIVED",
                me.getCustomerName() + " asked you to be their trusted person");
        return overview(user, me);
    }

    @Transactional
    public Map<String, Object> cancelInvite(User user, Customer me, HttpServletRequest httpRequest) {
        lockCustomer(me.getCustomerId());
        LocalDateTime now = LocalDateTime.now();
        TrustedPerson r = liveLocked(me.getCustomerId(), now).stream()
                .filter(x -> TrustedPerson.INVITED.equals(x.getStatus())).findFirst()
                .orElseThrow(() -> new TransferException(HttpStatus.CONFLICT, "NO_INVITATION", "There is no pending invitation."));
        r.setStatus(TrustedPerson.CANCELLED);
        r.setEndedAt(now);
        people.save(r);
        audit.recordActivity(user, "TRUSTED_PERSON_INVITE_CANCELLED", "Cancelled the TrustCircle invitation", httpRequest);
        return overview(user, me);
    }

    /** RBI draft (Commercial Banks 76FZC): ANY threshold change, up or down, takes effect after 24 hours. */
    @Transactional
    public Map<String, Object> changeThreshold(User user, Customer me, Object thresholdValue, HttpServletRequest httpRequest) {
        BigDecimal value = threshold(thresholdValue);
        lockCustomer(me.getCustomerId());
        LocalDateTime now = LocalDateTime.now();
        TrustedPerson r = changeable(me.getCustomerId(), now);
        if (r.getRemovalAt() != null) {
            throw new TransferException(HttpStatus.CONFLICT, "TRUST_CIRCLE_REMOVAL_PENDING",
                    "Removal is already scheduled. Cancel it first to change the amount.");
        }
        if (value.compareTo(TrustCircleRules.effectiveThreshold(r, now)) == 0) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "TRUST_CIRCLE_SAME_THRESHOLD", "That is already your amount.");
        }
        r.setPendingThreshold(value);
        r.setPendingThresholdAt(now.plusHours(coolingHours));
        people.save(r);
        audit.recordActivity(user, "TRUSTED_PERSON_THRESHOLD_CHANGE_REQUESTED", "Approval amount will change to "
                + rupees(value) + " on " + r.getPendingThresholdAt().format(WHEN), httpRequest);
        auditFor(r.getTrustedUserId(), "TRUSTED_PERSON_THRESHOLD_CHANGE_REQUESTED", me.getCustomerName()
                + " is changing their approval amount to " + rupees(value) + " (from " + r.getPendingThresholdAt().format(WHEN) + ")");
        return overview(user, me);
    }

    /** Opt out / remove the trusted person: takes effect after 24 hours (also after a step-down). */
    @Transactional
    public Map<String, Object> requestRemoval(User user, Customer me, HttpServletRequest httpRequest) {
        lockCustomer(me.getCustomerId());
        LocalDateTime now = LocalDateTime.now();
        TrustedPerson r = changeable(me.getCustomerId(), now);
        if (r.getRemovalAt() != null) {
            throw new TransferException(HttpStatus.CONFLICT, "TRUST_CIRCLE_REMOVAL_PENDING", "Removal is already scheduled.");
        }
        r.setRemovalAt(now.plusHours(coolingHours));
        r.setPendingThreshold(null);
        r.setPendingThresholdAt(null);
        people.save(r);
        audit.recordActivity(user, "TRUSTED_PERSON_REMOVAL_REQUESTED", "TrustCircle ends on "
                + r.getRemovalAt().format(WHEN), httpRequest);
        auditFor(r.getTrustedUserId(), "TRUSTED_PERSON_REMOVAL_REQUESTED", me.getCustomerName()
                + " is removing you as their trusted person (from " + r.getRemovalAt().format(WHEN) + ")");
        return overview(user, me);
    }

    @Transactional
    public Map<String, Object> cancelPendingChange(User user, Customer me, HttpServletRequest httpRequest) {
        lockCustomer(me.getCustomerId());
        LocalDateTime now = LocalDateTime.now();
        TrustedPerson r = changeable(me.getCustomerId(), now);
        if (r.getRemovalAt() == null && r.getPendingThreshold() == null) {
            throw new TransferException(HttpStatus.CONFLICT, "NO_PENDING_CHANGE", "There is no pending change.");
        }
        r.setRemovalAt(null);
        r.setPendingThreshold(null);
        r.setPendingThresholdAt(null);
        people.save(r);
        audit.recordActivity(user, "TRUSTED_PERSON_CHANGE_CANCELLED", "Cancelled the pending TrustCircle change", httpRequest);
        return overview(user, me);
    }

    // ================================================================ trusted person: relationships

    @Transactional
    public Map<String, Object> accept(User me, Customer mine, Long relationshipId, HttpServletRequest httpRequest) {
        TrustedPerson r = lockRelationshipOfOtherCustomer(relationshipId);
        if (!r.getTrustedUserId().equals(me.getId()) || !TrustedPerson.INVITED.equals(r.getStatus())) {
            throw new TransferException(HttpStatus.CONFLICT, "NO_INVITATION", "This invitation is no longer open.");
        }
        Customer owner = customers.findById(r.getCustomerId()).orElseThrow();
        checkEligible(owner, mine);
        LocalDateTime now = LocalDateTime.now();
        r.setStatus(TrustedPerson.ACTIVE);
        r.setAcceptedAt(now);
        r.setActivatesAt(now.plusHours(coolingHours));
        people.save(r);
        audit.recordActivity(me, "TRUSTED_PERSON_ACCEPTED", "Agreed to be " + owner.getCustomerName()
                + "'s trusted person (active from " + r.getActivatesAt().format(WHEN) + ")", httpRequest);
        auditFor(r.getUserId(), "TRUSTED_PERSON_ACCEPTED", mine.getCustomerName()
                + " accepted. TrustCircle protects your payments from " + r.getActivatesAt().format(WHEN));
        return overview(me, mine);
    }

    @Transactional
    public Map<String, Object> decline(User me, Customer mine, Long relationshipId, HttpServletRequest httpRequest) {
        TrustedPerson r = lockRelationshipOfOtherCustomer(relationshipId);
        if (!r.getTrustedUserId().equals(me.getId()) || !TrustedPerson.INVITED.equals(r.getStatus())) {
            throw new TransferException(HttpStatus.CONFLICT, "NO_INVITATION", "This invitation is no longer open.");
        }
        r.setStatus(TrustedPerson.DECLINED);
        r.setEndedAt(LocalDateTime.now());
        people.save(r);
        audit.recordActivity(me, "TRUSTED_PERSON_DECLINED", "Declined a TrustCircle invitation", httpRequest);
        auditFor(r.getUserId(), "TRUSTED_PERSON_DECLINED", mine.getCustomerName() + " declined your TrustCircle invitation");
        return overview(me, mine);
    }

    /**
     * The trusted person withdraws, effective immediately (no one can be forced to
     * keep approving). Protection is NOT silently dropped: if TrustCircle was in
     * force, the customer's payments above the threshold are blocked until they
     * set up a new trusted person or the 24-hour opt-out finishes.
     */
    @Transactional
    public Map<String, Object> stepDown(User me, Customer mine, Long relationshipId, HttpServletRequest httpRequest) {
        TrustedPerson r = lockRelationshipOfOtherCustomer(relationshipId);
        LocalDateTime now = LocalDateTime.now();
        String st = TrustCircleRules.effectiveState(r, now);
        if (!r.getTrustedUserId().equals(me.getId())
                || !(TrustedPerson.ACTIVE.equals(st) || TrustCircleRules.ACTIVATING.equals(st))) {
            throw new TransferException(HttpStatus.CONFLICT, "NOT_ACTIVE", "You are not an active trusted person here.");
        }
        boolean wasProtecting = TrustedPerson.ACTIVE.equals(st);
        r.setStatus(wasProtecting ? TrustedPerson.STEPPED_DOWN : TrustedPerson.ENDED);
        if (!wasProtecting) {
            r.setEndedAt(now);
        }
        r.setRemovalAt(null);
        r.setPendingThreshold(null);
        r.setPendingThresholdAt(null);
        people.save(r);
        int cancelled = cancelLive(r.getId(), now);
        audit.recordActivity(me, "TRUSTED_PERSON_STEPPED_DOWN", "Stopped being a trusted person"
                + (cancelled > 0 ? " (" + cancelled + " open request(s) cancelled)" : ""), httpRequest);
        auditFor(r.getUserId(), "TRUSTED_PERSON_STEPPED_DOWN", mine.getCustomerName() + " stepped down as your trusted person."
                + (wasProtecting ? " Payments above " + rupees(TrustCircleRules.effectiveThreshold(r, now))
                + " are paused until you choose a new trusted person or remove TrustCircle." : ""));
        return overview(me, mine);
    }

    // ================================================================ overview (both roles)

    /** Everything the TrustCircle panel shows. Also delivers pending requests (starts their clock). */
    @Transactional
    public Map<String, Object> overview(User user, Customer me) {
        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", enabled);
        out.put("minThreshold", minThreshold);
        out.put("coolingHours", coolingHours);
        out.put("approvalMinutes", approvalMinutes);

        // my trusted person(s): the live relationship(s), newest first
        List<Map<String, Object>> mine = new ArrayList<>();
        for (TrustedPerson r : people.findByCustomerIdAndStatusInOrderByIdDesc(me.getCustomerId(), LIVE)) {
            String st = TrustCircleRules.effectiveState(r, now);
            if (TrustedPerson.ENDED.equals(st)) continue;
            Map<String, Object> m = relationshipView(r, st, now);
            m.put("trustedName", customerName(r.getTrustedCustomerId()));
            mine.add(m);
        }
        out.put("myCircle", mine);

        // people who chose me
        List<Map<String, Object>> protecting = new ArrayList<>();
        for (TrustedPerson r : people.findByTrustedUserIdAndStatusInOrderByIdDesc(user.getId(),
                List.of(TrustedPerson.INVITED, TrustedPerson.ACTIVE))) {
            String st = TrustCircleRules.effectiveState(r, now);
            if (TrustedPerson.ENDED.equals(st)) continue;
            Map<String, Object> m = relationshipView(r, st, now);
            m.put("customerName", customerName(r.getCustomerId()));
            protecting.add(m);
        }
        out.put("protecting", protecting);
        out.put("requestsForMe", requestsForMe(user));

        List<Map<String, Object>> sent = new ArrayList<>();
        for (TrustedApproval a : approvals.findTop10ByUserIdOrderByIdDesc(user.getId())) {
            sent.add(senderView(a, now, true));
        }
        out.put("myRequests", sent);
        return out;
    }

    // ================================================================ housekeeping

    @Scheduled(cron = "0 31 * * * *")
    @Transactional
    public void housekeeping() {
        try {
            LocalDateTime now = LocalDateTime.now();
            approvals.expireDue(now);
            approvals.deleteOldClosed(now.minusDays(30));
        } catch (RuntimeException e) {
            log.warn("TrustCircle housekeeping skipped this hour: {}", e.toString());
        }
    }

    // ================================================================ helpers

    /** Relationship no longer active: every unused request of it is cancelled (locked, latest data). */
    private int cancelLive(Long relationshipId, LocalDateTime now) {
        List<TrustedApproval> live = approvals.findLiveForUpdate(relationshipId);
        for (TrustedApproval a : live) {
            a.setStatus(TrustedApproval.CANCELLED);
            a.setDecidedAt(now);
            approvals.save(a);
        }
        return live.size();
    }

    /** Step 1 of the lock order, for the transfer when Scam Shield is not present. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockCustomerInTransaction(Long customerId) {
        if (customerId != null) {
            lockCustomer(customerId);
        }
    }

    /** Customer row lock: step 1 of the lock order (same SQL as Scam Shield). */
    private void lockCustomer(Long customerId) {
        em.createNativeQuery("SELECT customer_id FROM customers WHERE customer_id = ? FOR UPDATE")
                .setParameter(1, customerId)
                .getResultList();
    }

    /**
     * The customer's live relationships, locked (latest committed data), with due
     * time-based changes written back: a pending threshold that has come into
     * force, a finished removal (ENDED, its open requests cancelled), and a
     * stepped-down relationship replaced by a newly active one (ENDED).
     */
    private List<TrustedPerson> liveLocked(Long customerId, LocalDateTime now) {
        List<TrustedPerson> rows = people.findForCustomerForUpdate(customerId, LIVE);
        List<TrustedPerson> live = new ArrayList<>();
        boolean anyActive = false;
        for (TrustedPerson r : rows) {
            String st = TrustCircleRules.effectiveState(r, now);
            if (TrustedPerson.ENDED.equals(st)) {
                r.setStatus(TrustedPerson.ENDED);
                r.setEndedAt(r.getRemovalAt());
                people.save(r);
                cancelLive(r.getId(), now);
                auditFor(r.getUserId(), "TRUSTED_PERSON_REMOVED", "TrustCircle ended (24-hour removal finished)");
                continue;
            }
            if (r.getPendingThreshold() != null && r.getPendingThresholdAt() != null
                    && !now.isBefore(r.getPendingThresholdAt())) {
                r.setThreshold(r.getPendingThreshold());
                r.setPendingThreshold(null);
                r.setPendingThresholdAt(null);
                people.save(r);
            }
            if (TrustedPerson.ACTIVE.equals(st)) {
                anyActive = true;
            }
            live.add(r);
        }
        if (anyActive) {
            List<TrustedPerson> keep = new ArrayList<>();
            for (TrustedPerson r : live) {
                if (TrustedPerson.STEPPED_DOWN.equals(r.getStatus())) {
                    r.setStatus(TrustedPerson.ENDED);
                    r.setEndedAt(now);
                    people.save(r);
                } else {
                    keep.add(r);
                }
            }
            live = keep;
        }
        return live;
    }

    /** The relationship a customer can change (threshold / removal / cancel change). */
    private TrustedPerson changeable(Long customerId, LocalDateTime now) {
        for (TrustedPerson r : liveLocked(customerId, now)) {
            String st = TrustCircleRules.effectiveState(r, now);
            if (TrustedPerson.ACTIVE.equals(st) || TrustCircleRules.ACTIVATING.equals(st)) {
                return r;
            }
        }
        for (TrustedPerson r : liveLocked(customerId, now)) {
            if (TrustedPerson.STEPPED_DOWN.equals(TrustCircleRules.effectiveState(r, now))) {
                return r;
            }
        }
        throw new TransferException(HttpStatus.CONFLICT, "NO_TRUST_CIRCLE", "You have no trusted person set up.");
    }

    /** Trusted-person actions on someone else's relationship: lock THAT customer's row first, then the relationship. */
    private TrustedPerson lockRelationshipOfOtherCustomer(Long relationshipId) {
        Long ownerCustomerId = relationshipId == null ? null : people.findCustomerIdById(relationshipId).orElse(null);
        if (ownerCustomerId == null) {
            throw new TransferException(HttpStatus.NOT_FOUND, "NO_INVITATION", "Not found.");
        }
        lockCustomer(ownerCustomerId);
        return people.findForUpdate(relationshipId).orElseThrow();
    }

    /** RBI-draft eligibility that the app's data supports: 18+, staff-approved ID document, a different phone. */
    private void checkEligible(Customer owner, Customer trusted) {
        if (!TrustCircleRules.isAdult(trusted.getDateOfBirth(), LocalDate.now())) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "TRUSTED_PERSON_NOT_ADULT",
                    "A trusted person must be 18 or older (with a date of birth on their profile).");
        }
        Number approvedDocs = (Number) em.createNativeQuery(
                        "SELECT COUNT(*) FROM customer_id_documents WHERE customer_id = ? AND verification_status = 'APPROVED'")
                .setParameter(1, trusted.getCustomerId())
                .getSingleResult();
        if (approvedDocs.longValue() == 0) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "TRUSTED_PERSON_NO_ID",
                    "A trusted person needs an ID document approved by the bank.");
        }
        // RBI draft: the trusted person's mobile must differ from the customer's. That can only be
        // established if BOTH are present and valid, so missing or invalid numbers are refused.
        if (TrustCircleRules.normalMobile(owner.getPhone()) == null) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "OWNER_NO_VALID_PHONE",
                    "TrustCircle needs a valid mobile number on the customer's profile. Please update it first.");
        }
        if (TrustCircleRules.normalMobile(trusted.getPhone()) == null) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "TRUSTED_PERSON_NO_PHONE",
                    "A trusted person needs a valid mobile number on their profile.");
        }
        if (TrustCircleRules.samePhone(owner.getPhone(), trusted.getPhone())) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "TRUSTED_PERSON_SAME_PHONE",
                    "A trusted person's phone number must be different from yours.");
        }
    }

    private TrustedApproval ownRequest(User user, String approvalId) {
        String id = approvalId == null ? "" : approvalId.trim();
        return approvals.findByApprovalId(id).filter(a -> a.getUserId().equals(user.getId()))
                .orElseThrow(this::requestNotFound);
    }

    private TrustedApproval myPendingRequest(User me, String approvalId, LocalDateTime now) {
        String id = approvalId == null ? "" : approvalId.trim();
        TrustedApproval a = approvals.findByApprovalId(id).orElseThrow(this::requestNotFound);
        checkMyPending(me, a, now);
        return a;
    }

    private void checkMyPending(User me, TrustedApproval a, LocalDateTime now) {
        if (!a.getTrustedUserId().equals(me.getId())) {
            throw requestNotFound();
        }
        String s = refreshedStatus(a, now);
        if (!TrustedApproval.PENDING.equals(s)) {
            throw new TransferException(HttpStatus.CONFLICT, "TRUSTED_APPROVAL_CLOSED",
                    "This request is already " + s.toLowerCase(Locale.ROOT) + ".");
        }
        TrustedPerson rel = people.findById(a.getRelationshipId()).orElse(null);
        if (rel == null || !TrustedPerson.ACTIVE.equals(TrustCircleRules.effectiveState(rel, now))) {
            throw new TransferException(HttpStatus.CONFLICT, "TRUSTED_APPROVAL_CLOSED",
                    "You are no longer this customer's trusted person.");
        }
    }

    private TransferException requestNotFound() {
        return new TransferException(HttpStatus.NOT_FOUND, "TRUSTED_APPROVAL_NOT_FOUND", "Approval request not found.");
    }

    /** Status with time applied: a PENDING past its deadline, or an APPROVED past its validity, is EXPIRED. */
    private String refreshedStatus(TrustedApproval a, LocalDateTime now) {
        boolean pendingOver = TrustedApproval.PENDING.equals(a.getStatus()) && !now.isBefore(a.getDeadlineAt());
        boolean approvedOver = TrustedApproval.APPROVED.equals(a.getStatus())
                && a.getApprovedUntil() != null && !now.isBefore(a.getApprovedUntil());
        return pendingOver || approvedOver ? TrustedApproval.EXPIRED : a.getStatus();
    }

    private Map<String, Object> senderView(TrustedApproval a, LocalDateTime now, boolean reused) {
        String s = refreshedStatus(a, now);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("approvalId", a.getApprovalId());
        m.put("status", s);
        m.put("reused", reused);
        m.put("trustedName", firstNameOfUserId(a.getTrustedUserId()));
        m.put("amount", a.getAmount());
        m.put("recipientName", a.getRecipientName());
        m.put("recipientAccount", mask(a.getRecipientAccountNumber()));
        m.put("seen", a.getNotifiedAt() != null);
        LocalDateTime until = TrustedApproval.APPROVED.equals(s) ? a.getApprovedUntil() : a.getDeadlineAt();
        m.put("secondsLeft", TrustedApproval.PENDING.equals(s) || TrustedApproval.APPROVED.equals(s)
                ? secondsLeft(until, now) : 0);
        return m;
    }

    private Map<String, Object> relationshipView(TrustedPerson r, String state, LocalDateTime now) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("state", state);
        m.put("threshold", TrustCircleRules.effectiveThreshold(r, now));
        m.put("activatesAt", r.getActivatesAt() == null ? null : r.getActivatesAt().format(WHEN));
        m.put("pendingThreshold", r.getPendingThreshold());
        m.put("pendingThresholdAt", r.getPendingThresholdAt() == null ? null : r.getPendingThresholdAt().format(WHEN));
        m.put("removalAt", r.getRemovalAt() == null ? null : r.getRemovalAt().format(WHEN));
        return m;
    }

    private BigDecimal threshold(Object value) {
        BigDecimal t;
        try {
            t = new BigDecimal(String.valueOf(value).trim()).setScale(2, RoundingMode.HALF_UP);
        } catch (RuntimeException e) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "TRUST_CIRCLE_THRESHOLD", "Enter an amount in rupees.");
        }
        if (t.compareTo(minThreshold) < 0 || t.compareTo(new BigDecimal("100000000")) > 0) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "TRUST_CIRCLE_THRESHOLD",
                    "The amount must be at least " + rupees(minThreshold) + ".");
        }
        return t;
    }

    private void requireEnabled() {
        if (!enabled) {
            throw new TransferException(HttpStatus.SERVICE_UNAVAILABLE, "TRUST_CIRCLE_OFF", "TrustCircle is switched off.");
        }
    }

    private void auditFor(Long userId, String action, String details) {
        customers.findByUserId(userId).map(Customer::getUser)
                .ifPresent(u -> audit.recordActivity(u, action, details, null));
    }

    private String customerName(Long customerId) {
        return customerId == null ? "-" : customers.findById(customerId).map(Customer::getCustomerName).orElse("-");
    }

    private String firstName(Long customerId) {
        String n = customerName(customerId);
        return n.contains(" ") ? n.substring(0, n.indexOf(' ')) : n;
    }

    private String firstNameOfUserId(Long userId) {
        return customers.findByUserId(userId).map(c -> firstName(c.getCustomerId())).orElse("your trusted person");
    }

    private String firstNameOfUser(User u) {
        return firstNameOfUserId(u.getId());
    }

    private static int secondsLeft(LocalDateTime until, LocalDateTime now) {
        return until == null ? 0 : (int) Math.max(0, Duration.between(now, until).getSeconds());
    }

    private static String rupees(BigDecimal v) {
        return "Rs " + v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    static String mask(String accountNumber) {
        if (accountNumber == null) return "-";
        String a = accountNumber.trim();
        return a.length() <= 4 ? "****" : "X".repeat(a.length() - 4) + a.substring(a.length() - 4);
    }
}
