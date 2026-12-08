package com.epdcl.webdisplay.controller;

import com.epdcl.webdisplay.dto.AccountDto;
import com.epdcl.webdisplay.dto.TransactionDto;
import com.epdcl.webdisplay.entity.Employee;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.exception.AccountException;
import com.epdcl.webdisplay.exception.InvalidAmountException;
import com.epdcl.webdisplay.repo.EmployeeRepository;
import com.epdcl.webdisplay.service.impl.AccountService;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.service.security.scam.ScamCheckRequiredException;
import com.epdcl.webdisplay.service.security.scam.ScamShieldService;
import com.epdcl.webdisplay.service.security.trust.TrustCircleService;
import com.epdcl.webdisplay.service.security.trust.TrustedApprovalRequiredException;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpRequiredException;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpService;
import com.epdcl.webdisplay.util.Money;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/accounts")
public class AccountController {

    private static final Logger logger =
            LogManager.getLogger(AccountController.class);

    private final AccountService accountService;
    private final EmployeeRepository employeeRepository;
    private final CustomerRepository customerRepository;
    private final TransferOtpService transferOtpService;
    private final AuditService auditService;

    public AccountController(
            AccountService accountService,
            EmployeeRepository employeeRepository,
            CustomerRepository customerRepository,
            TransferOtpService transferOtpService,
            AuditService auditService) {

        this.accountService = accountService;
        this.employeeRepository = employeeRepository;
        this.customerRepository = customerRepository;
        this.transferOtpService = transferOtpService;
        this.auditService = auditService;
    }

    // TrustCircle (optional so existing constructors and tests stay the same).
    private TrustCircleService trustCircle;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTrustCircle(TrustCircleService trustCircle) {
        this.trustCircle = trustCircle;
    }

    // Scam Shield (optional so existing constructors and tests stay the same).
    private ScamShieldService scamShield;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setScamShield(ScamShieldService scamShield) {
        this.scamShield = scamShield;
    }

    // Add Account
    @PostMapping
    public ResponseEntity<AccountDto> addAccount(
            @RequestBody AccountDto accountDto) {

        AccountDto savedAccount =
                accountService.createAccount(accountDto);

        return new ResponseEntity<>(savedAccount, HttpStatus.CREATED);
    }

    // Get Account By ID
    @GetMapping("/{id}")
    public ResponseEntity<AccountDto> getAccountById(
            @PathVariable Long id) {

        return ResponseEntity.ok(accountService.getAccountById(id));
    }

    // Get Account By Account Number
    @GetMapping("/number/{accountNumber}")
    public ResponseEntity<AccountDto> getAccountByAccountNumber(
            @PathVariable String accountNumber) {

        return ResponseEntity.ok(
                accountService.getAccountByAccountNumber(accountNumber));
    }

    // Deposit
    @PutMapping("/{id}/deposit")
    public ResponseEntity<AccountDto> deposit(
            @PathVariable Long id,
            @RequestBody Map<String, Object> request) {

        BigDecimal amount = Money.parsePositive(
                request == null ? null : request.get("amount"), "Deposit amount");

        AccountDto accountDto = accountService.deposit(id, amount);

        return ResponseEntity.ok(accountDto);
    }

    // Withdraw
    @PutMapping("/{id}/withdraw")
    public ResponseEntity<AccountDto> withdraw(
            @PathVariable Long id,
            @RequestBody Map<String, Object> request) {

        BigDecimal amount = Money.parsePositive(
                request == null ? null : request.get("amount"), "Withdrawal amount");

        AccountDto accountDto = accountService.withdraw(id, amount);

        return ResponseEntity.ok(accountDto);
    }

    // Get All Accounts
    @GetMapping
    public ResponseEntity<List<AccountDto>> getAllAccounts() {

        List<AccountDto> accounts = accountService.getAllAccounts();

        logger.info("Fetching all accounts");

        return ResponseEntity.ok(accounts);
    }

    // Deactivate Account
    @PutMapping("/{id}/deactivate")
    public ResponseEntity<String> deactivateAccount(
            @PathVariable Long id) {

        accountService.deactivateAccount(id);

        return ResponseEntity.ok("Account deactivated successfully");
    }

    // Activate Account
    @PutMapping("/{id}/activate")
    public ResponseEntity<String> activateAccount(
            @PathVariable Long id) {

        accountService.activateAccount(id);

        return ResponseEntity.ok("Account activated successfully");
    }

    // Get Transaction History
    @GetMapping("/{id}/transactions")
    public ResponseEntity<List<TransactionDto>> getTransactionHistory(
            @PathVariable Long id) {

        List<TransactionDto> transactions =
                accountService.getTransactionHistory(id);

        return ResponseEntity.ok(transactions);
    }

    // Edit Account Details
    @PutMapping("/{id}/edit")
    public AccountDto updateAccount(
            @PathVariable Long id,
            @RequestBody AccountDto accountDto) {

        return accountService.updateAccount(
                id,
                accountDto.getAccountHolderName(),
                accountDto.getBranchName(),
                accountDto.getDistrict()
        );
    }

    // Get Logged-In Employee
    @GetMapping("/me")
    public ResponseEntity<Map<String, String>> getLoggedInEmployee(
            HttpSession session) {

        User user = (User) session.getAttribute("loggedInUser");

        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        Employee employee = employeeRepository.findByUserId(user.getId())
                .orElseThrow(() ->
                        new RuntimeException("Employee profile not found"));

        return ResponseEntity.ok(
                Map.of("employeeName", employee.getEmployeeName())
        );
    }
    // Transfer Money
    //
    // Step 1: the page sends recipient + amount (+ an Idempotency-Key header).
    //   If a one-time code is needed (first transfer to this recipient, or a
    //   large amount) the answer is HTTP 428 with a challengeId; a code is sent
    //   to the customer's phone / e-mail. No money has moved.
    // Step 2: the page sends the same transfer again with challengeId + otp.
    @PutMapping("/{id}/transfer")
    public ResponseEntity<?> transfer(
            @PathVariable Long id,
            @RequestBody Map<String, Object> request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyHeader,
            HttpSession session,
            HttpServletRequest httpRequest) {

        User user = (User) session.getAttribute("loggedInUser");

        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        // Missing fields are a problem with the request (400), not "account not found".
        if (request == null
                || request.get("recipientAccountNumber") == null
                || String.valueOf(request.get("recipientAccountNumber")).isBlank()) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "RECIPIENT_REQUIRED",
                    "Recipient account number is required");
        }
        if (request.get("amount") == null) {
            throw new InvalidAmountException("Transfer amount is required");
        }

        Customer customer = customerRepository.findByUserId(user.getId())
                .orElseThrow(() ->
                        new AccountException("Customer profile not found"));

        String recipientAccountNumber =
                String.valueOf(request.get("recipientAccountNumber")).trim();

        if (recipientAccountNumber.isBlank()) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "RECIPIENT_REQUIRED",
                    "Recipient account number is required");
        }

        BigDecimal amount = Money.parsePositive(request.get("amount"), "Transfer amount");
        // Required for every transfer, from every client: it is what guarantees a
        // repeated request (double click, retry, script) can never move money twice.
        String idempotencyKey = idempotencyKey(
                idempotencyHeader != null ? idempotencyHeader : request.get("idempotencyKey"));
        if (idempotencyKey == null) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "MISSING_IDEMPOTENCY_KEY",
                    "Every transfer needs a unique request ID (Idempotency-Key header). "
                            + "Please refresh the page and try again.");
        }

        Long recipientAccountId = accountService.resolveRecipientAccountId(recipientAccountNumber);
        String binding = TransferOtpService.binding(id, recipientAccountNumber, amount);

        String challengeId = text(request.get("otpChallengeId"));
        String otp = text(request.get("otp"));
        if (challengeId != null && otp != null) {
            try {
                transferOtpService.verify(user.getId(), challengeId, otp, binding);
            } catch (TransferException wrongCode) {
                auditService.recordActivity(user, "TRANSFER_OTP_FAILED",
                        wrongCode.getMessage() + " (transfer of " + amount.toPlainString() + " to account "
                                + mask(recipientAccountNumber) + ")", httpRequest);
                throw wrongCode;
            }
        } else {
            challengeId = null;
        }

        AccountService.TransferResult result;
        try {
            result = accountService.transfer(new AccountService.TransferCommand(
                    id, customer.getCustomerId(), user.getId(), recipientAccountId,
                    recipientAccountNumber, amount, idempotencyKey, challengeId,
                    text(request.get("scamCheckId")), text(request.get("trustedApprovalId"))));
        } catch (TransferException refused) {
            // No money moved. Recorded so the customer (Security Center) and the bank
            // manager (Risk Review > Refused attempts) can see blocked attempts too.
            auditService.recordActivity(user, "TRANSFER_REFUSED",
                    refused.getCode() + ": " + refused.getMessage() + " (transfer of " + amount.toPlainString()
                            + " to account " + mask(recipientAccountNumber) + ")", httpRequest);
            throw refused;
        } catch (TrustedApprovalRequiredException needsApproval) {
            // TrustCircle: no money moved and NO one-time code was sent. The approval
            // request is created (or reused) in its own transaction, bound to the
            // exact transfer the service validated (including its request ID).
            if (trustCircle == null) {
                throw new IllegalStateException("TrustCircle is not available");
            }
            Map<String, Object> body = new LinkedHashMap<>(
                    trustCircle.request(user, customer.getCustomerId(), needsApproval, httpRequest));
            body.put("code", "TRUSTED_APPROVAL_REQUIRED");
            body.put("trustedApprovalRequired", true);
            body.put("threshold", needsApproval.getThreshold());
            body.put("message", "Payments above Rs " + needsApproval.getThreshold().toPlainString()
                    + " need your trusted person's approval.");
            return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED).body(body);
        } catch (ScamCheckRequiredException needsCheck) {
            // Scam Shield: no money moved and NO one-time code was sent. The check is
            // issued in its own transaction (the transfer's transaction rolled back),
            // bound to the sender / recipient / amount the transfer validated.
            if (scamShield == null) {
                throw new IllegalStateException("Scam Shield is not available");
            }
            ScamShieldService.Issued issued = scamShield.issue(user.getId(), customer.getCustomerId(),
                    needsCheck.getSenderAccountId(), needsCheck.getRecipientAccountNumber(), needsCheck.getAmount());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("code", "SCAM_CHECK_REQUIRED");
            body.put("scamCheckRequired", true);
            body.put("checkId", issued.checkId());
            body.put("expiresInSeconds", issued.expiresInSeconds());
            body.put("reasons", needsCheck.getReasons());
            body.put("questions", ScamShieldService.questions());
            body.put("warning", ScamShieldService.WARNING);
            body.put("message", "Before this payment, please answer three quick safety questions.");
            return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED).body(body);
        } catch (TransferOtpRequiredException needsCode) {
            String destination = customer.getPhone() != null && !customer.getPhone().isBlank()
                    ? customer.getPhone() : user.getEmail();
            TransferOtpService.Issued issued = transferOtpService.issue(user.getId(), binding, destination);
            auditService.recordActivity(user, "TRANSFER_OTP_SENT",
                    "One-time code sent to " + issued.sentTo() + " for a transfer of "
                            + amount.toPlainString() + " to account " + mask(recipientAccountNumber)
                            + " (" + String.join(" ", needsCode.getReasons()) + ")", httpRequest);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("code", "OTP_REQUIRED");
            body.put("otpRequired", true);
            body.put("challengeId", issued.challengeId());
            body.put("sentTo", issued.sentTo());
            body.put("expiresInSeconds", issued.expiresInSeconds());
            body.put("reasons", needsCode.getReasons());
            body.put("message", "Enter the 6-digit code sent to " + issued.sentTo() + " to confirm this transfer.");
            return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED).body(body);
        }

        if (!result.replayed()) {
            auditService.recordActivity(user, "TRANSFER_SENT",
                    "Transferred " + result.amount().toPlainString() + " to account "
                            + mask(recipientAccountNumber) + ", reference " + result.referenceNumber()
                            + (result.otpVerified() ? " (confirmed with one-time code)" : ""), httpRequest);
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("account", result.account());
        body.put("referenceNumber", result.referenceNumber());
        body.put("amount", result.amount());
        body.put("recipientName", result.recipientName());
        body.put("otpVerified", result.otpVerified());
        body.put("replayed", result.replayed());
        body.put("message", result.replayed()
                ? "This transfer was already completed (reference " + result.referenceNumber() + ")."
                : "Money transferred successfully. Reference: " + result.referenceNumber());
        return ResponseEntity.ok(body);
    }

    private static String text(Object value) {
        if (value == null) return null;
        String t = value.toString().trim();
        return t.isEmpty() ? null : t;
    }

    /** Optional; when present must be 8-64 letters, digits, '-' or '_'. */
    static String idempotencyKey(Object raw) {
        String key = text(raw);
        if (key == null) return null;
        if (!key.matches("[A-Za-z0-9_-]{8,64}")) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
                    "Invalid request ID. Please refresh the page and try again.");
        }
        return key;
    }

    private static String mask(String accountNumber) {
        return accountNumber.length() > 4
                ? "XXXX" + accountNumber.substring(accountNumber.length() - 4) : "XXXX";
    }

    // Verify Recipient Account
    @GetMapping("/recipient/{accountNumber}")
    public ResponseEntity<Map<String, String>> verifyRecipient(
            @PathVariable String accountNumber,
            HttpSession session) {

        User user = (User) session.getAttribute("loggedInUser");

        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        String recipientName =
                accountService.verifyRecipientAccount(accountNumber);

        return ResponseEntity.ok(
                Map.of("recipientName", recipientName)
        );
    }



}