package com.epdcl.webdisplay.mapper;

import java.math.BigDecimal;
import com.epdcl.webdisplay.dto.AccountDto;
import com.epdcl.webdisplay.entity.Account;

public class AccountMapper {

    public static Account mapToAccount(AccountDto accountDto) {

        Account account = new Account();

        account.setAccountNumber(accountDto.getAccountNumber());
        account.setAccountHolderName(accountDto.getAccountHolderName());
        account.setAccountType(accountDto.getAccountType() == null
                ? "SAVINGS" : accountDto.getAccountType().trim().toUpperCase());
        // A new account always starts at 0.00; money only enters through a
        // recorded deposit, never through the account-creation request.
        account.setBalance(BigDecimal.ZERO.setScale(2));
        account.setActive(accountDto.isActive());

        account.setBranchName(accountDto.getBranchName());
        account.setDistrict(accountDto.getDistrict());

        return account;
    }

    public static AccountDto mapToAccountDto(Account account) {

        AccountDto accountDto = new AccountDto();

        accountDto.setId(String.valueOf(account.getId()));
        accountDto.setAccountNumber(account.getAccountNumber());
        accountDto.setAccountHolderName(account.getAccountHolderName());
        accountDto.setAccountType(account.getAccountType());
        accountDto.setBalance(account.getBalance());
        accountDto.setActive(account.isActive());
        accountDto.setCreatedAt(account.getCreatedAt());

        accountDto.setBranchName(account.getBranchName());
        accountDto.setDistrict(account.getDistrict());

        // Customer ID
        if (account.getCustomer() != null) {
            accountDto.setCustomerId(account.getCustomer().getCustomerId());
        }

        return accountDto;
    }
}