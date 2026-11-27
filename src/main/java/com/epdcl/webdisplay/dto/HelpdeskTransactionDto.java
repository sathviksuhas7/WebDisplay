package com.epdcl.webdisplay.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class HelpdeskTransactionDto {

    private Long transactionId;
    private String accountNumber;
    private String transactionType;
    private BigDecimal amount;
    private LocalDateTime transactionDate;
    private BigDecimal balanceAfterTransaction;

    public HelpdeskTransactionDto(
            Long transactionId,
            String accountNumber,
            String transactionType,
            BigDecimal amount,
            LocalDateTime transactionDate,
            BigDecimal balanceAfterTransaction) {

        this.transactionId = transactionId;
        this.accountNumber = accountNumber;
        this.transactionType = transactionType;
        this.amount = amount;
        this.transactionDate = transactionDate;
        this.balanceAfterTransaction = balanceAfterTransaction;
    }

    public Long getTransactionId() { return transactionId; }
    public String getAccountNumber() { return accountNumber; }
    public String getTransactionType() { return transactionType; }
    public BigDecimal getAmount() { return amount; }
    public LocalDateTime getTransactionDate() { return transactionDate; }
    public BigDecimal getBalanceAfterTransaction() { return balanceAfterTransaction; }
}