
package com.epdcl.webdisplay.service.impl;

import com.epdcl.webdisplay.dto.AccountDto;
import com.epdcl.webdisplay.dto.TransactionDto;
import com.epdcl.webdisplay.dto.CustomerAccountStatementDto;
import com.epdcl.webdisplay.dto.HelpdeskAccountDto;
import com.epdcl.webdisplay.dto.HelpdeskTransactionDto;

import com.epdcl.webdisplay.entity.Account;
import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.Transaction;
import com.epdcl.webdisplay.entity.BankTransaction;

import com.epdcl.webdisplay.exception.AccountException;
import com.epdcl.webdisplay.mapper.AccountMapper;
import com.epdcl.webdisplay.mapper.TransactionMapper;

import com.epdcl.webdisplay.repo.AccountRepository;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.repo.TransactionRepository;
import com.epdcl.webdisplay.repo.BankTransactionRepository;
import com.epdcl.webdisplay.entity.TransferReview;
import com.epdcl.webdisplay.exception.TransferException;
import com.epdcl.webdisplay.repo.AuditLogRepository;
import com.epdcl.webdisplay.repo.TransferReviewRepository;
import com.epdcl.webdisplay.service.security.SecuritySettingsService;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpRequiredException;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpService;
import com.epdcl.webdisplay.service.security.transfer.TransferRules;
import com.epdcl.webdisplay.util.Money;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.http.HttpStatus;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Collectors;
import java.math.BigDecimal;

import com.epdcl.webdisplay.audit.annotation.Audited;

@Service
public class AccountServiceImpl implements AccountService {

    private static final Logger riskLog = LogManager.getLogger("TRANSFER_SECURITY");

    /** Audit actions that mean "someone changed how this customer is reached or signs in". */
    private static final List<String> SECURITY_CHANGE_ACTIONS = List.of(
            "CUSTOMER_PHONE_UPDATED", "CUSTOMER_EMAIL_UPDATED", "PASSWORD_CHANGED",
            "LOGIN_LOCKED", "SECURITY_REPORTED_NOT_ME");

    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;
    private final CustomerRepository customerRepository;
    private final BankTransactionRepository bankTransactionRepository;
    private final SecuritySettingsService securitySettings;
    private final TransferOtpService transferOtpService;
    private final TransferReviewRepository transferReviewRepository;
    private final AuditLogRepository auditLogRepository;

    public AccountServiceImpl(
            AccountRepository accountRepository,
            TransactionRepository transactionRepository,
            CustomerRepository customerRepository,
            BankTransactionRepository bankTransactionRepository,
            SecuritySettingsService securitySettings,
            TransferOtpService transferOtpService,
            TransferReviewRepository transferReviewRepository,
            AuditLogRepository auditLogRepository) {

        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
        this.customerRepository = customerRepository;
        this.bankTransactionRepository = bankTransactionRepository;
        this.securitySettings = securitySettings;
        this.transferOtpService = transferOtpService;
        this.transferReviewRepository = transferReviewRepository;
        this.auditLogRepository = auditLogRepository;
    }

    // Generate Account Number
    private String generateAccountNumber() {

        String prefix = "DC";

        String date = LocalDate.now()
                .format(DateTimeFormatter.ofPattern("ddMMyy"));

        int randomNumber = new Random().nextInt(10000);

        return prefix + date + String.format("%04d", randomNumber);
    }

    // Create a master bank transaction
    private BankTransaction createBankTransaction(
            Account fromAccount,
            Account toAccount,
            String transactionType,
            BigDecimal amount,
            String description,
            Long initiatedBy) {
        return createBankTransaction(fromAccount, toAccount, transactionType, amount,
                description, initiatedBy, null);
    }

    private BankTransaction createBankTransaction(
            Account fromAccount,
            Account toAccount,
            String transactionType,
            BigDecimal amount,
            String description,
            Long initiatedBy,
            String idempotencyKey) {

        BankTransaction bankTransaction = new BankTransaction();

        bankTransaction.setReferenceNumber(
                "BT" + UUID.randomUUID().toString()
                        .replace("-", "").toUpperCase());

        if (fromAccount != null) {
            bankTransaction.setFromAccountId(fromAccount.getId());
            bankTransaction.setFromAccountNumber(
                    fromAccount.getAccountNumber());
            bankTransaction.setFromAccountName(
                    fromAccount.getAccountHolderName());
        }

        if (toAccount != null) {
            bankTransaction.setToAccountId(toAccount.getId());
            bankTransaction.setToAccountNumber(
                    toAccount.getAccountNumber());
            bankTransaction.setToAccountName(
                    toAccount.getAccountHolderName());
        }

        bankTransaction.setTransactionType(transactionType);
        bankTransaction.setAmount(amount);
        bankTransaction.setIdempotencyKey(idempotencyKey);
        bankTransaction.setStatus("SUCCESS");
        bankTransaction.setDescription(description);
        bankTransaction.setInitiatedBy(initiatedBy);

        return bankTransactionRepository.save(bankTransaction);
    }

    // Create an account-wise ledger entry
    private void createLedgerEntry(
            Account account,
            BankTransaction bankTransaction,
            String transactionType,
            BigDecimal amount,
            BigDecimal balanceAfterTransaction) {

        Transaction transaction = new Transaction();

        transaction.setAccount(account);
        transaction.setBankTransaction(bankTransaction);
        transaction.setTransactionType(transactionType);
        transaction.setAmount(amount);
        transaction.setBalanceAfterTransaction(
                balanceAfterTransaction);

        transactionRepository.save(transaction);
    }

    // Add Account and Link It to a Customer
    @Audited(
            action = "ACCOUNT_CREATED",
            details = "Bank account was created"
    )
    @Override
    @Transactional
    public AccountDto createAccount(AccountDto accountDto) {

        if (accountDto.getCustomerId() == null) {
            throw new AccountException("Customer ID is required");
        }
        String accountType = accountDto.getAccountType() == null
                ? "SAVINGS" : accountDto.getAccountType().trim().toUpperCase();
        if (!accountType.equals("SAVINGS") && !accountType.equals("CURRENT")) {
            throw new AccountException("Select a valid account type.");
        }
        accountDto.setAccountType(accountType);

        if (accountRepository.existsByCustomerCustomerId(
                accountDto.getCustomerId())) {
            throw new AccountException(
                    "Customer already has an account. Only one account is permitted per customer.");
        }

        Customer customer = customerRepository.findById(
                        accountDto.getCustomerId())
                .orElseThrow(() ->
                        new AccountException("Customer not found"));

        String accountNumber;

        do {
            accountNumber = generateAccountNumber();
        } while (accountRepository.existsByAccountNumber(accountNumber));

        Account account = AccountMapper.mapToAccount(accountDto);

        account.setAccountNumber(accountNumber);
        account.setCustomer(customer);
        account.setAccountHolderName(customer.getCustomerName());

        Account accountSaved = accountRepository.save(account);

        return AccountMapper.mapToAccountDto(accountSaved);
    }

    // Get Account By ID
    @Override
    public AccountDto getAccountById(Long id) {

        Account account = accountRepository.findById(id)
                .orElseThrow(() ->
                        new AccountException("Account not found"));

        return AccountMapper.mapToAccountDto(account);
    }

    // Deposit
    @Transactional
    @Override
    public AccountDto deposit(Long id, BigDecimal amount) {

        if (amount == null || amount.signum() <= 0) {
            throw new com.epdcl.webdisplay.exception.InvalidAmountException(
                    "Deposit amount must be greater than zero");
        }
        amount = Money.of(amount);

        Account account = accountRepository.findByIdForUpdate(id)
                .orElseThrow(() ->
                        new AccountException("Account not found"));

        if (!account.isActive()) {
            throw new AccountException(
                    "Account is inactive. Transactions are not allowed.");
        }

        BigDecimal total = Money.of(account.getBalance()).add(amount);
        account.setBalance(total);

        Account savedAccount = accountRepository.save(account);

        Long customerId = account.getCustomer() != null
                ? account.getCustomer().getCustomerId()
                : null;

        BankTransaction bankTransaction = createBankTransaction(
                null,
                savedAccount,
                "DEPOSIT",
                amount,
                "Cash deposit",
                customerId
        );

        createLedgerEntry(
                savedAccount,
                bankTransaction,
                "DEPOSIT",
                amount,
                total
        );

        return AccountMapper.mapToAccountDto(savedAccount);
    }

    // Withdraw
    @Transactional
    @Override
    public AccountDto withdraw(Long id, BigDecimal amount) {

        if (amount == null || amount.signum() <= 0) {
            throw new com.epdcl.webdisplay.exception.InvalidAmountException(
                    "Withdrawal amount must be greater than zero");
        }
        amount = Money.of(amount);

        Account account = accountRepository.findByIdForUpdate(id)
                .orElseThrow(() ->
                        new AccountException("Account not found"));

        if (!account.isActive()) {
            throw new AccountException(
                    "Account is inactive. Transactions are not allowed.");
        }

        if (Money.isLess(account.getBalance(), amount)) {
            throw new AccountException("Insufficient funds");
        }

        BigDecimal total = Money.of(account.getBalance()).subtract(amount);
        account.setBalance(total);

        Account savedAccount = accountRepository.save(account);

        Long customerId = account.getCustomer() != null
                ? account.getCustomer().getCustomerId()
                : null;

        BankTransaction bankTransaction = createBankTransaction(
                savedAccount,
                null,
                "WITHDRAWAL",
                amount,
                "Cash withdrawal",
                customerId
        );

        createLedgerEntry(
                savedAccount,
                bankTransaction,
                "WITHDRAWAL",
                amount,
                total
        );

        return AccountMapper.mapToAccountDto(savedAccount);
    }

    // Get All Accounts
    @Override
    public List<AccountDto> getAllAccounts() {

        List<Account> accounts = accountRepository.findAll();

        return accounts.stream()
                .map(AccountMapper::mapToAccountDto)
                .collect(Collectors.toList());
    }

    // Get Accounts By Customer ID
    @Override
    @Transactional(readOnly = true)
    public List<AccountDto> getAccountsByCustomerId(Long customerId) {

        List<Account> accounts =
                accountRepository.findByCustomerCustomerId(customerId);

        return accounts.stream()
                .map(AccountMapper::mapToAccountDto)
                .collect(Collectors.toList());
    }

    // Get Account By Account Number
    @Override
    public AccountDto getAccountByAccountNumber(String accountNumber) {

        Account account = accountRepository
                .findByAccountNumber(accountNumber)
                .orElseThrow(() ->
                        new AccountException("Account not found"));

        return AccountMapper.mapToAccountDto(account);
    }

    // Deactivate Account
    @Audited(
            action = "ACCOUNT_DEACTIVATED",
            details = "Account was deactivated"
    )
    @Override
    public void deactivateAccount(Long id) {

        Account account = accountRepository.findById(id)
                .orElseThrow(() ->
                        new AccountException("Account not found"));

        account.setActive(false);

        accountRepository.save(account);
    }

    // Activate Account
    @Audited(
            action = "ACCOUNT_ACTIVATED",
            details = "Account was activated"
    )
    @Override
    public void activateAccount(Long id) {

        Account account = accountRepository.findById(id)
                .orElseThrow(() ->
                        new AccountException("Account not found"));

        account.setActive(true);

        accountRepository.save(account);
    }

    // Get Transaction History
    @Override
    @Transactional(readOnly = true)
    public List<TransactionDto> getTransactionHistory(Long accountId) {

        accountRepository.findById(accountId)
                .orElseThrow(() ->
                        new AccountException("Account not found"));

        List<Transaction> transactions =
                transactionRepository
                        .findByAccount_IdOrderByTransactionDateDesc(accountId);

        return transactions.stream()
                .map(TransactionMapper::mapToTransactionDto)
                .collect(Collectors.toList());
    }

    // Get Transaction History for a Specific Customer
    @Override
    @Transactional(readOnly = true)
    public List<TransactionDto> getCustomerTransactionHistory(
            Long accountId, Long customerId) {

        Account account = accountRepository
                .findByIdAndCustomerCustomerId(accountId, customerId)
                .orElseThrow(() ->
                        new AccountException(
                                "Account not found for this customer"));

        List<Transaction> transactions =
                transactionRepository
                        .findByAccount_IdOrderByTransactionDateDesc(
                                account.getId());

        return transactions.stream()
                .map(TransactionMapper::mapToTransactionDto)
                .collect(Collectors.toList());
    }

    @Override
    @Transactional(readOnly = true)
    public List<TransactionDto> getCustomerTransactionsForPeriod(
            Long accountId, Long customerId, LocalDate fromDate, LocalDate toDate) {
        if (fromDate == null || toDate == null || fromDate.isAfter(toDate)) {
            throw new AccountException("Select a valid statement date range.");
        }
        if (toDate.isAfter(LocalDate.now())) {
            throw new AccountException("Statement end date cannot be in the future.");
        }
        Account account = accountRepository
                .findByIdAndCustomerCustomerId(accountId, customerId)
                .orElseThrow(() -> new AccountException("Account not found for this customer"));
        List<Transaction> transactions = transactionRepository
                .findByAccount_IdAndTransactionDateBetweenOrderByTransactionDateDesc(
                        account.getId(),
                        fromDate.atStartOfDay(),
                        toDate.plusDays(1).atStartOfDay().minusNanos(1));
        return transactions.stream()
                .map(TransactionMapper::mapToTransactionDto)
                .collect(Collectors.toList());
    }

    // Edit Account
    @Audited(
            action = "ACCOUNT_UPDATED",
            details = "Bank account details were updated"
    )
    @Override
    public AccountDto updateAccount(
            Long id,
            String accountHolderName,
            String branchName,
            String district) {

        if (accountHolderName == null
                || accountHolderName.trim().isEmpty()) {
            throw new AccountException(
                    "Account holder name cannot be empty");
        }

        if (branchName == null || branchName.trim().isEmpty()) {
            throw new AccountException("Branch name cannot be empty");
        }

        if (district == null || district.trim().isEmpty()) {
            throw new AccountException("District cannot be empty");
        }

        Account account = accountRepository.findById(id)
                .orElseThrow(() ->
                        new AccountException("Account not found"));

        if (!account.isActive()) {
            throw new AccountException(
                    "Cannot edit an inactive account");
        }

        account.setAccountHolderName(accountHolderName.trim());
        account.setBranchName(branchName.trim());
        account.setDistrict(district.trim());

        Account savedAccount = accountRepository.save(account);

        return AccountMapper.mapToAccountDto(savedAccount);
    }

    // Get Customer Account Statement
    @Override
    @Transactional(readOnly = true)
    public CustomerAccountStatementDto getCustomerAccountStatement(
            Long accountId, Long customerId) {

        Account account = accountRepository
                .findByIdAndCustomerCustomerId(accountId, customerId)
                .orElseThrow(() ->
                        new AccountException(
                                "Account not found for this customer"));

        List<TransactionDto> transactions =
                getCustomerTransactionHistory(accountId, customerId);

        return new CustomerAccountStatementDto(
                account.getAccountNumber(),
                account.getAccountHolderName(),
                account.getAccountType(),
                account.getBranchName(),
                account.getDistrict(),
                account.getBalance(),
                account.isActive(),
                transactions
        );
    }

    // Helpdesk Views Customer Accounts
    @Override
    @Transactional(readOnly = true)
    public List<HelpdeskAccountDto> getHelpdeskCustomerAccounts(
            Long customerId) {

        List<Account> accounts =
                accountRepository.findByCustomerCustomerId(customerId);

        return accounts.stream()
                .map(account -> {

                    String accountNumber = account.getAccountNumber();

                    String maskedNumber = accountNumber.length() > 4
                            ? "XXXX" + accountNumber.substring(
                            accountNumber.length() - 4)
                            : "XXXX";

                    return new HelpdeskAccountDto(
                            maskedNumber,
                            account.getAccountHolderName(),
                            account.getBranchName(),
                            account.getDistrict(),
                            account.isActive()
                    );
                })
                .collect(Collectors.toList());
    }

    // Helpdesk Views Customer Transaction History
    @Override
    @Transactional(readOnly = true)
    public List<HelpdeskTransactionDto> getHelpdeskCustomerTransactions(
            Long customerId) {

        List<Account> accounts =
                accountRepository.findByCustomerCustomerId(customerId);

        return accounts.stream()
                .flatMap(account ->
                        transactionRepository
                                .findByAccount_IdOrderByTransactionDateDesc(
                                        account.getId())
                                .stream()
                                .map(transaction -> {

                                    String number =
                                            account.getAccountNumber();

                                    String maskedNumber = number.length() > 4
                                            ? "XXXX" + number.substring(
                                            number.length() - 4)
                                            : "XXXX";

                                    return new HelpdeskTransactionDto(
                                            transaction.getId(),
                                            maskedNumber,
                                            transaction.getTransactionType(),
                                            transaction.getAmount(),
                                            transaction.getTransactionDate(),
                                            transaction.getBalanceAfterTransaction()
                                    );
                                }))
                .collect(Collectors.toList());
    }

    // Transfer Money
    @Override
    @Transactional(readOnly = true)
    public Long resolveRecipientAccountId(String recipientAccountNumber) {
        if (recipientAccountNumber == null || recipientAccountNumber.isBlank()) {
            throw new AccountException("Recipient account number is required");
        }
        return accountRepository.findIdByAccountNumber(recipientAccountNumber.trim())
                .orElseThrow(() -> new AccountException("Recipient account not found"));
    }

    /*
     * ORDER MATTERS. The first statements in this transaction are the two row
     * locks. MySQL (REPEATABLE READ) fixes a transaction's read snapshot at its
     * first plain read, so every check below (daily limit, duplicate request,
     * first-time recipient, balance) runs AFTER the sender is locked and sees
     * every earlier transfer from this account. Two simultaneous requests are
     * therefore processed one after the other and can never both pass a limit.
     */
    @Override
    @Transactional
    public TransferResult transfer(TransferCommand c) {

        if (c.amount() == null || c.amount().signum() <= 0) {
            throw new com.epdcl.webdisplay.exception.InvalidAmountException("Transfer amount must be greater than zero");
        }
        if (c.senderAccountId() == null || c.recipientAccountId() == null) {
            throw new AccountException("Sender and recipient accounts are required");
        }
        if (c.senderAccountId().equals(c.recipientAccountId())) {
            throw new AccountException("Cannot transfer to the same account");
        }
        if (c.idempotencyKey() == null || c.idempotencyKey().isBlank()) {
            throw new TransferException(HttpStatus.BAD_REQUEST, "MISSING_IDEMPOTENCY_KEY",
                    "Every transfer needs a unique request ID.");
        }
        BigDecimal amount = Money.of(c.amount());

        // 0) Scam Shield: lock the sender's CUSTOMER row first, so a "Yes" answer and a
        //    transfer from any account of the same customer run one after the other
        //    (lock order everywhere: customer, accounts, check). Also a locking read,
        //    so the read snapshot is still taken after the locks.
        if (scamShield != null && (scamShield.enabled() || (trustCircle != null && trustCircle.enabled()))) {
            scamShield.lockCustomer(c.customerId());
        } else if (trustCircle != null && trustCircle.enabled()) {
            trustCircle.lockCustomerInTransaction(c.customerId());
        }

        // 1) Lock both accounts in ID order (prevents deadlocks).
        Long firstId = Math.min(c.senderAccountId(), c.recipientAccountId());
        Long secondId = Math.max(c.senderAccountId(), c.recipientAccountId());
        Account first = accountRepository.findByIdForUpdate(firstId)
                .orElseThrow(() -> new AccountException("Account not found"));
        Account second = accountRepository.findByIdForUpdate(secondId)
                .orElseThrow(() -> new AccountException("Account not found"));
        Account sender = first.getId().equals(c.senderAccountId()) ? first : second;
        Account recipient = sender == first ? second : first;

        // 2) Ownership and identity checks.
        if (sender.getCustomer() == null
                || !c.customerId().equals(sender.getCustomer().getCustomerId())) {
            throw new AccountException("Sender account not found");
        }
        if (c.recipientAccountNumber() == null
                || !recipient.getAccountNumber().equalsIgnoreCase(c.recipientAccountNumber().trim())) {
            throw new AccountException("Recipient account not found");
        }

        // 3) Duplicate request (double click, network retry): return the first result.
        {
            Optional<BankTransaction> previous = bankTransactionRepository
                    .findFirstByInitiatedByAndIdempotencyKey(c.customerId(), c.idempotencyKey());
            if (previous.isPresent()) {
                BankTransaction p = previous.get();
                boolean same = "TRANSFER".equals(p.getTransactionType())
                        && sender.getId().equals(p.getFromAccountId())
                        && recipient.getId().equals(p.getToAccountId())
                        && p.getAmount() != null && p.getAmount().compareTo(amount) == 0;
                if (!same) {
                    throw new TransferException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                            "This request ID was already used for a different transfer. Please start a new transfer.");
                }
                return new TransferResult(AccountMapper.mapToAccountDto(sender), p.getReferenceNumber(),
                        p.getAmount(), p.getToAccountName(), true, false);
            }
        }

        // 4) Account state.
        if (!sender.isActive() || !recipient.isActive()) {
            throw new AccountException("Both accounts must be active");
        }
        if (sender.isTransfersFrozen()) {
            throw new TransferException(HttpStatus.LOCKED, "TRANSFERS_FROZEN",
                    "Outgoing transfers from this account are frozen for your protection"
                            + (sender.getFrozenReason() == null ? "" : " (" + sender.getFrozenReason() + ")")
                            + ". Please contact the Helpdesk to restore them.");
        }

        // 4b) Emergency Security Mode: all transfers paused.
        com.epdcl.webdisplay.service.security.incident.EmergencyModeService.State emergencyState =
                emergency == null ? com.epdcl.webdisplay.service.security.incident.EmergencyModeService.State.NORMAL
                        : emergency.get();
        if (emergencyState.pauseAllTransfers()) {
            throw new TransferException(HttpStatus.SERVICE_UNAVAILABLE, "TRANSFERS_PAUSED",
                    "Transfers are temporarily paused for security reasons. Your money is safe; please try again later.");
        }

        // 5) Limits set by the admin.
        SecuritySettingsService.Settings limits = securitySettings.get();
        if (amount.compareTo(limits.perTransferLimit()) > 0) {
            throw new TransferException(HttpStatus.UNPROCESSABLE_ENTITY, "PER_TRANSFER_LIMIT",
                    "The maximum for a single transfer is " + TransferRules.rupees(limits.perTransferLimit()) + ".");
        }
        LocalDateTime now = LocalDateTime.now();
        BigDecimal sentToday = Money.of(transactionRepository.sumAmountSince(
                sender.getId(), "TRANSFER_DEBIT", now.toLocalDate().atStartOfDay()));
        if (sentToday.add(amount).compareTo(limits.dailyLimit()) > 0) {
            BigDecimal left = limits.dailyLimit().subtract(sentToday).max(BigDecimal.ZERO);
            throw new TransferException(HttpStatus.UNPROCESSABLE_ENTITY, "DAILY_LIMIT",
                    "This transfer would go over your daily transfer limit of "
                            + TransferRules.rupees(limits.dailyLimit()) + ". You can still send "
                            + TransferRules.rupees(left) + " today.");
        }
        if (Money.isLess(sender.getBalance(), amount)) {
            throw new TransferException(HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_FUNDS", "Insufficient funds");
        }

        // 6) One-time code for a first-time recipient or a large amount.
        boolean newRecipient = !bankTransactionRepository
                .existsByFromAccountIdAndToAccountIdAndTransactionTypeAndStatus(
                        sender.getId(), recipient.getId(), "TRANSFER", "SUCCESS");
        if (newRecipient && emergencyState.pauseNewRecipients()) {
            throw new TransferException(HttpStatus.SERVICE_UNAVAILABLE, "NEW_RECIPIENTS_PAUSED",
                    "Transfers to new recipients are temporarily paused for security reasons. "
                            + "Transfers to people you have paid before still work.");
        }

        // 6a) Scam Shield. Runs BEFORE the one-time code, so no code is sent while
        //     a scammer may be on the line. The accounts are already locked, so a
        //     "Yes" answered a moment ago is always seen here.
        boolean recentChange = c.userId() != null && auditLogRepository
                .existsByUserIdAndActionInAndCreatedAtAfter(c.userId(), SECURITY_CHANGE_ACTIONS, now.minusHours(24));
        boolean scamCheckPassed = false;
        if (scamShield != null && scamShield.enabled()) {
            scamShield.enforceCoolingOff(c.customerId(), newRecipient, recipient.getAccountNumber());
            List<String> scamReasons = TransferRules.scamCheckReasons(newRecipient, amount,
                    Money.of(sender.getBalance()), recentChange, limits.otpThreshold(), limits.reviewThreshold());
            if (!scamReasons.isEmpty()) {
                // Used up here; if anything below fails (or a code is still needed),
                // the transaction rolls back and the check stays valid.
                if (!scamShield.consumePassed(c.userId(), c.scamCheckId(),
                        TransferOtpService.binding(sender.getId(), recipient.getAccountNumber(), amount))) {
                    throw new com.epdcl.webdisplay.service.security.scam.ScamCheckRequiredException(
                            scamReasons, sender.getId(), recipient.getAccountNumber(), amount);
                }
                scamCheckPassed = true;
            }
        }

        // 6b) TrustCircle (prototype inspired by RBI's proposed Trusted Person
        //     Mechanism): a transfer ABOVE the customer's threshold needs the
        //     trusted person's approval. After the Scam Shield questions, before
        //     the one-time code. The customer row is locked (step 0), so this reads
        //     the latest relationship state.
        if (trustCircle != null && trustCircle.enabled()) {
            com.epdcl.webdisplay.service.security.trust.TrustCircleService.Guard guard =
                    trustCircle.guard(c.customerId());
            if (guard.blocks()
                    && com.epdcl.webdisplay.service.security.trust.TrustCircleRules.needsApproval(amount, guard.threshold())) {
                throw new TransferException(HttpStatus.LOCKED, "TRUSTED_PERSON_UNAVAILABLE",
                        guard.trustedName() + " stepped down as your trusted person, so payments above Rs "
                                + guard.threshold().toPlainString() + " are paused. Choose a new trusted person, "
                                + "or remove TrustCircle (takes 24 hours), in the Security tab.");
            }
            if (guard.protects()
                    && com.epdcl.webdisplay.service.security.trust.TrustCircleRules.needsApproval(amount, guard.threshold())) {
                String binding = com.epdcl.webdisplay.service.security.trust.TrustCircleRules.binding(
                        sender.getId(), recipient.getId(), amount, c.idempotencyKey());
                // Used up here; if anything below fails (or a code is still needed),
                // the transaction rolls back and the approval stays usable.
                if (!trustCircle.consume(c.userId(), c.trustedApprovalId(), guard.relationshipId(), binding)) {
                    throw new com.epdcl.webdisplay.service.security.trust.TrustedApprovalRequiredException(
                            guard.relationshipId(), sender.getId(), recipient.getId(), recipient.getAccountNumber(),
                            recipient.getAccountHolderName(), amount, c.idempotencyKey(), guard.threshold());
                }
            }
        }

        List<String> otpReasons = new java.util.ArrayList<>(
                TransferRules.otpReasons(newRecipient, amount, limits.otpThreshold()));
        if (emergencyState.otpAllTransfers() && otpReasons.isEmpty()) {
            otpReasons.add("Extra security is on: every transfer needs a one-time code for now.");
        }
        boolean otpVerified = false;
        if (!otpReasons.isEmpty()) {
            if (c.otpChallengeId() == null || c.otpChallengeId().isBlank()) {
                throw new TransferOtpRequiredException(otpReasons);
            }
            transferOtpService.consume(c.userId(), c.otpChallengeId(),
                    TransferOtpService.binding(sender.getId(), recipient.getAccountNumber(), amount));
            otpVerified = true;
        }

        // 7) Move the money.
        BigDecimal balanceBefore = Money.of(sender.getBalance());
        int earlierRecent = (int) transactionRepository.countByAccount_IdAndTransactionTypeAndTransactionDateAfter(
                sender.getId(), "TRANSFER_DEBIT", now.minusMinutes(10));

        BigDecimal senderBalance = balanceBefore.subtract(amount);
        BigDecimal recipientBalance = Money.of(recipient.getBalance()).add(amount);
        sender.setBalance(senderBalance);
        recipient.setBalance(recipientBalance);
        accountRepository.save(sender);
        accountRepository.save(recipient);

        BankTransaction bankTransaction = createBankTransaction(
                sender, recipient, "TRANSFER", amount,
                "Account-to-account transfer", c.customerId(), c.idempotencyKey());
        createLedgerEntry(sender, bankTransaction, "TRANSFER_DEBIT", amount, senderBalance);
        createLedgerEntry(recipient, bankTransaction, "TRANSFER_CREDIT", amount, recipientBalance);

        // 8) Risk review (the transfer is done; staff look at flagged ones afterwards).
        long ageDays = sender.getCreatedAt() == null ? 365
                : Math.max(0, ChronoUnit.DAYS.between(sender.getCreatedAt(), now));
        TransferRules.Assessment risk = TransferRules.assess(new TransferRules.Signals(
                amount, balanceBefore, newRecipient, earlierRecent, ageDays, recentChange,
                limits.otpThreshold(), limits.reviewThreshold()));
        if (risk.flagged()) {
            TransferReview review = new TransferReview();
            review.setBankTransactionId(bankTransaction.getId());
            review.setReferenceNumber(bankTransaction.getReferenceNumber());
            review.setSenderAccountId(sender.getId());
            review.setSenderAccountNumber(sender.getAccountNumber());
            review.setSenderName(sender.getAccountHolderName());
            review.setCustomerId(c.customerId());
            review.setRecipientAccountNumber(recipient.getAccountNumber());
            review.setRecipientName(recipient.getAccountHolderName());
            review.setAmount(amount);
            review.setRiskScore(risk.score());
            String reasons = risk.reasonsText();
            if (scamCheckPassed) {
                reasons = "SCAM_CHECK (+0): Customer answered No to all scam safety questions. | " + reasons;
            }
            review.setReasons(reasons.length() > 1000 ? reasons.substring(0, 997) + "..." : reasons);
            review.setOtpVerified(otpVerified);
            transferReviewRepository.save(review);
            riskLog.warn("TRANSFER_FLAGGED ref={} account={} amount={} score={} reasons=[{}]",
                    bankTransaction.getReferenceNumber(), sender.getAccountNumber(), amount,
                    risk.score(), reasons);
        }

        return new TransferResult(AccountMapper.mapToAccountDto(sender),
                bankTransaction.getReferenceNumber(), amount, recipient.getAccountHolderName(),
                false, otpVerified);
    }

    @Override
    @Transactional(readOnly = true)
    public BigDecimal transferredToday(Long accountId, Long customerId) {
        Account account = accountRepository.findByIdAndCustomerCustomerId(accountId, customerId)
                .orElseThrow(() -> new AccountException("Account not found for this customer"));
        return Money.of(transactionRepository.sumAmountSince(
                account.getId(), "TRANSFER_DEBIT", LocalDate.now().atStartOfDay()));
    }

    // Verify Recipient Account
    @Override
    @Transactional(readOnly = true)
    public String verifyRecipientAccount(String accountNumber) {

        if (accountNumber == null || accountNumber.isBlank()) {
            throw new AccountException("Account number is required");
        }

        Account account = accountRepository
                .findByAccountNumber(accountNumber.trim())
                .orElseThrow(() ->
                        new AccountException(
                                "Recipient account not found"));

        if (!account.isActive()) {
            throw new AccountException(
                    "Recipient account is inactive");
        }

        return account.getAccountHolderName();
    }

    // Incident response (optional so existing constructors and tests stay the same).
    private com.epdcl.webdisplay.service.security.incident.EmergencyModeService emergency;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setEmergencyMode(com.epdcl.webdisplay.service.security.incident.EmergencyModeService emergency) {
        this.emergency = emergency;
    }

    // TrustCircle (optional so existing constructors and tests stay the same).
    private com.epdcl.webdisplay.service.security.trust.TrustCircleService trustCircle;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTrustCircle(com.epdcl.webdisplay.service.security.trust.TrustCircleService trustCircle) {
        this.trustCircle = trustCircle;
    }

    // Scam Shield (optional so existing constructors and tests stay the same).
    private com.epdcl.webdisplay.service.security.scam.ScamShieldService scamShield;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setScamShield(com.epdcl.webdisplay.service.security.scam.ScamShieldService scamShield) {
        this.scamShield = scamShield;
    }
}
