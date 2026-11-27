package com.epdcl.webdisplay.dto;

import java.math.BigDecimal;
import java.util.List;

public class CustomerAccountStatementDto {

    private String accountNumber;
    private String accountHolderName;
    private String accountType;
    private String branchName;
    private String district;
    private BigDecimal currentBalance;
    private boolean active;
    private List<TransactionDto> transactions;

    public CustomerAccountStatementDto(
            String accountNumber,
            String accountHolderName,
            String accountType,
            String branchName,
            String district,
            BigDecimal currentBalance,
            boolean active,
            List<TransactionDto> transactions) {

        this.accountNumber = accountNumber;
        this.accountHolderName = accountHolderName;
        this.accountType = accountType;
        this.branchName = branchName;
        this.district = district;
        this.currentBalance = currentBalance;
        this.active = active;
        this.transactions = transactions;
    }

    public String getAccountNumber() { return accountNumber; }
    public String getAccountHolderName() { return accountHolderName; }
    public String getAccountType() { return accountType; }
    public String getBranchName() { return branchName; }
    public String getDistrict() { return district; }
    public BigDecimal getCurrentBalance() { return currentBalance; }
    public boolean isActive() { return active; }
    public List<TransactionDto> getTransactions() { return transactions; }
}