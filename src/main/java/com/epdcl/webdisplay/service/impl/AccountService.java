package com.epdcl.webdisplay.service.impl;

import com.epdcl.webdisplay.dto.AccountDto;
import com.epdcl.webdisplay.dto.TransactionDto;
import com.epdcl.webdisplay.dto.CustomerAccountStatementDto;
import com.epdcl.webdisplay.dto.HelpdeskAccountDto;
import com.epdcl.webdisplay.dto.HelpdeskTransactionDto;

import java.math.BigDecimal;
import java.util.List;
import java.time.LocalDate;

public interface AccountService {

    AccountDto createAccount(AccountDto accountDto);

    AccountDto getAccountById(Long id);

    AccountDto getAccountByAccountNumber(String accountNumber);

    AccountDto deposit(Long id, BigDecimal amount);

    AccountDto withdraw(Long id, BigDecimal amount);

    List<AccountDto> getAllAccounts();

    void deactivateAccount(Long id);

    void activateAccount(Long id);

    AccountDto updateAccount(
            Long id,
            String accountHolderName,
            String branchName,
            String district
    );

    /**
     * One customer transfer.
     *
     * @param idempotencyKey  optional client key; retrying with the same key never moves money twice
     * @param otpChallengeId  a one-time code challenge already verified for exactly this transfer, or null
     * @param scamCheckId     a Scam Shield check answered "No" to all questions for exactly this transfer, or null
     * @param trustedApprovalId a TrustCircle approval given by the trusted person for exactly this transfer, or null
     */
    record TransferCommand(
            Long senderAccountId,
            Long customerId,
            Long userId,
            Long recipientAccountId,
            String recipientAccountNumber,
            BigDecimal amount,
            String idempotencyKey,
            String otpChallengeId,
            String scamCheckId,
            String trustedApprovalId) {

        /** Without a Scam Shield check id (callers from before Scam Shield). */
        public TransferCommand(Long senderAccountId, Long customerId, Long userId, Long recipientAccountId,
                               String recipientAccountNumber, BigDecimal amount, String idempotencyKey,
                               String otpChallengeId) {
            this(senderAccountId, customerId, userId, recipientAccountId, recipientAccountNumber, amount,
                    idempotencyKey, otpChallengeId, null, null);
        }

        /** Without a TrustCircle approval id (callers from before TrustCircle). */
        public TransferCommand(Long senderAccountId, Long customerId, Long userId, Long recipientAccountId,
                               String recipientAccountNumber, BigDecimal amount, String idempotencyKey,
                               String otpChallengeId, String scamCheckId) {
            this(senderAccountId, customerId, userId, recipientAccountId, recipientAccountNumber, amount,
                    idempotencyKey, otpChallengeId, scamCheckId, null);
        }
    }

    /** Outcome of a transfer. {@code replayed} = an earlier identical request already did it. */
    record TransferResult(
            AccountDto account,
            String referenceNumber,
            BigDecimal amount,
            String recipientName,
            boolean replayed,
            boolean otpVerified) { }

    /** Looks up a recipient's account id by account number (read-only, before the transfer). */
    Long resolveRecipientAccountId(String recipientAccountNumber);

    TransferResult transfer(TransferCommand command);

    /** Today's transfer usage of one of the customer's accounts, for the limits banner. */
    BigDecimal transferredToday(Long accountId, Long customerId);

    List<TransactionDto> getTransactionHistory(Long accountId);

    CustomerAccountStatementDto getCustomerAccountStatement(
            Long accountId,
            Long customerId
    );

    List<AccountDto> getAccountsByCustomerId(Long customerId);

    List<TransactionDto> getCustomerTransactionHistory(
            Long accountId,
            Long customerId
    );

    List<TransactionDto> getCustomerTransactionsForPeriod(
            Long accountId, Long customerId, LocalDate fromDate, LocalDate toDate
    );

    List<HelpdeskAccountDto> getHelpdeskCustomerAccounts(Long customerId);

    List<HelpdeskTransactionDto> getHelpdeskCustomerTransactions(
            Long customerId
    );

    String verifyRecipientAccount(String accountNumber);
}