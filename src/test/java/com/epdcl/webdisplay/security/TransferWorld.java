package com.epdcl.webdisplay.security;

import com.epdcl.webdisplay.audit.AuditService;
import com.epdcl.webdisplay.entity.Account;
import com.epdcl.webdisplay.entity.AppSetting;
import com.epdcl.webdisplay.entity.AuditLog;
import com.epdcl.webdisplay.entity.BankTransaction;
import com.epdcl.webdisplay.entity.Customer;
import com.epdcl.webdisplay.entity.Role;
import com.epdcl.webdisplay.entity.Transaction;
import com.epdcl.webdisplay.entity.TransferOtpChallenge;
import com.epdcl.webdisplay.entity.TransferReview;
import com.epdcl.webdisplay.entity.User;
import com.epdcl.webdisplay.entity.UserActiveSession;
import com.epdcl.webdisplay.repo.AccountRepository;
import com.epdcl.webdisplay.repo.AppSettingRepository;
import com.epdcl.webdisplay.repo.AuditLogRepository;
import com.epdcl.webdisplay.repo.BankTransactionRepository;
import com.epdcl.webdisplay.repo.CustomerRepository;
import com.epdcl.webdisplay.repo.TransactionRepository;
import com.epdcl.webdisplay.repo.TransferOtpChallengeRepository;
import com.epdcl.webdisplay.repo.TransferReviewRepository;
import com.epdcl.webdisplay.repo.UserActiveSessionRepository;
import com.epdcl.webdisplay.service.impl.AccountServiceImpl;
import com.epdcl.webdisplay.service.impl.OtpDeliveryService;
import com.epdcl.webdisplay.service.security.SecuritySettingsService;
import com.epdcl.webdisplay.service.security.transfer.TransferOtpService;
import com.epdcl.webdisplay.testsupport.Fakes;

import org.springframework.security.crypto.password.PasswordEncoder;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A small in-memory bank for transfer tests: two customers (Ravi, Sita), each
 * with one account, plus every repository the transfer code uses.
 */
class TransferWorld {

    final Fakes.Table<Account> accounts = new Fakes.Table<>();
    final Fakes.Table<Transaction> ledger = new Fakes.Table<>();
    final Fakes.Table<BankTransaction> bankTx = new Fakes.Table<>();
    final Fakes.Table<Customer> customers = new Fakes.Table<>();
    final Fakes.Table<TransferReview> reviews = new Fakes.Table<>();
    final Fakes.Table<AuditLog> audit = new Fakes.Table<>();
    final Fakes.Table<AppSetting> settingRows = new Fakes.Table<>();
    final Fakes.Table<TransferOtpChallenge> otps = new Fakes.Table<>();
    final List<String> deliveredCodes = new ArrayList<>();
    final List<String> deliveredTo = new ArrayList<>();

    final User raviUser = user(10L, "ravi");
    final User sitaUser = user(11L, "sita");
    final Customer ravi;
    final Customer sita;
    final Account raviAcc;
    final Account sitaAcc;

    final AccountServiceImpl service;
    final TransferOtpService otpService;
    final SecuritySettingsService settings;
    final AuditService auditService;

    static final PasswordEncoder SHA = new PasswordEncoder() {
        public String encode(CharSequence raw) {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(raw.toString().getBytes(StandardCharsets.UTF_8)));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        public boolean matches(CharSequence raw, String encoded) {
            return encode(raw).equals(encoded);
        }
    };

    TransferWorld() {
        ravi = customer(1L, raviUser, "Ravi", "9876543210");
        sita = customer(2L, sitaUser, "Sita", "9123456780");
        raviAcc = account(100L, "DC2511250100", ravi, "50000.00");
        sitaAcc = account(200L, "DC2511250200", sita, "1000.00");

        accounts.on("findByIdForUpdate", a -> Optional.ofNullable(accounts.rows.get(a[0])))
                .on("findIdByAccountNumber", a -> accounts.all().stream()
                        .filter(x -> x.getAccountNumber().equalsIgnoreCase((String) a[0])).map(Account::getId).findFirst())
                .on("findByIdAndCustomerCustomerId", a -> accounts.all().stream()
                        .filter(x -> x.getId().equals(a[0]) && x.getCustomer().getCustomerId().equals(a[1])).findFirst())
                .on("findByCustomerCustomerId", a -> accounts.all().stream()
                        .filter(x -> x.getCustomer().getCustomerId().equals(a[0])).toList())
                .on("findByTransfersFrozenTrueOrderByFrozenAtDesc", a -> accounts.all().stream()
                        .filter(Account::isTransfersFrozen).toList())
                .on("freeze", a -> {
                    Account x = accounts.rows.get(a[0]);
                    if (x == null || x.isTransfersFrozen()) return 0;
                    x.setTransfersFrozen(true);
                    x.setFrozenReason((String) a[1]);
                    x.setFrozenAt((LocalDateTime) a[2]);
                    return 1;
                })
                .on("updateFrozenReason", a -> {
                    Account x = accounts.rows.get(a[0]);
                    if (x == null || !x.isTransfersFrozen()) return 0;
                    x.setFrozenReason((String) a[1]);
                    return 1;
                })
                .on("unfreeze", a -> {
                    Account x = accounts.rows.get(a[0]);
                    if (x == null || !x.isTransfersFrozen()) return 0;
                    x.setTransfersFrozen(false);
                    x.setFrozenReason(null);
                    x.setFrozenAt(null);
                    return 1;
                });
        ledger.on("sumAmountSince", a -> ledger.all().stream()       // like SQL SUM: null when no rows
                        .filter(t -> t.getAccount().getId().equals(a[0]) && t.getTransactionType().equals(a[1])
                                && !t.getTransactionDate().isBefore((LocalDateTime) a[2]))
                        .map(Transaction::getAmount).reduce(BigDecimal::add).orElse(null))
                .on("countByAccount_IdAndTransactionTypeAndTransactionDateAfter", a -> ledger.all().stream()
                        .filter(t -> t.getAccount().getId().equals(a[0]) && t.getTransactionType().equals(a[1])
                                && t.getTransactionDate().isAfter((LocalDateTime) a[2])).count())
                .on("findByAccount_IdOrderByTransactionDateDesc", a -> ledger.all().stream()
                        .filter(t -> t.getAccount().getId().equals(a[0])).toList());
        bankTx.on("findFirstByInitiatedByAndIdempotencyKey", a -> bankTx.all().stream()
                        .filter(b -> Objects.equals(b.getInitiatedBy(), a[0]) && Objects.equals(b.getIdempotencyKey(), a[1]))
                        .findFirst())
                .on("existsByFromAccountIdAndToAccountIdAndTransactionTypeAndStatus", a -> bankTx.all().stream()
                        .anyMatch(b -> Objects.equals(b.getFromAccountId(), a[0]) && Objects.equals(b.getToAccountId(), a[1])
                                && b.getTransactionType().equals(a[2]) && b.getStatus().equals(a[3])));
        audit.on("existsByUserIdAndActionInAndCreatedAtAfter", a -> audit.all().stream()
                        .anyMatch(l -> Objects.equals(l.getUserId(), a[0]) && ((Collection<?>) a[1]).contains(l.getAction())
                                && l.getCreatedAt().isAfter((LocalDateTime) a[2])))
                .on("findTop30ByUserIdAndActionInOrderByCreatedAtDesc", a -> audit.all().stream()
                        .filter(l -> Objects.equals(l.getUserId(), a[0]) && ((Collection<?>) a[1]).contains(l.getAction()))
                        .sorted((x, y) -> y.getCreatedAt().compareTo(x.getCreatedAt())).limit(30).toList())
                .on("findTop30ByUsernameIgnoreCaseAndActionInOrderByCreatedAtDesc", a -> audit.all().stream()
                        .filter(l -> l.getUsername().equalsIgnoreCase((String) a[0]) && ((Collection<?>) a[1]).contains(l.getAction()))
                        .sorted((x, y) -> y.getCreatedAt().compareTo(x.getCreatedAt())).limit(30).toList())
                .on("findTop100ByActionInAndCreatedAtAfterOrderByCreatedAtDesc", a -> audit.all().stream()
                        .filter(l -> ((Collection<?>) a[0]).contains(l.getAction()) && l.getCreatedAt().isAfter((LocalDateTime) a[1]))
                        .sorted((x, y) -> y.getCreatedAt().compareTo(x.getCreatedAt())).limit(100).toList())
                .on("countByUsernameIgnoreCaseAndActionInAndCreatedAtAfter", a -> audit.all().stream()
                        .filter(l -> l.getUsername().equalsIgnoreCase((String) a[0]) && ((Collection<?>) a[1]).contains(l.getAction())
                                && l.getCreatedAt().isAfter((LocalDateTime) a[2])).count());
        otps.on("findForUpdate", a -> otps.all().stream().filter(c -> c.getChallengeId().equals(a[0])).findFirst())
                .on("findByChallengeId", a -> otps.all().stream().filter(c -> c.getChallengeId().equals(a[0])).findFirst())
                .on("deleteUnusedForUser", a -> {
                    int before = otps.rows.size();
                    otps.rows.values().removeIf(c -> c.getUserId().equals(a[0]) && c.getUsedAt() == null);
                    return before - otps.rows.size();
                });
        customers.on("findByUserId", a -> customers.all().stream()
                .filter(c -> c.getUser().getId().equals(a[0])).findFirst());

        settings = new SecuritySettingsService(Fakes.repository(AppSettingRepository.class, settingRows));
        OtpDeliveryService delivery = (destination, otp, purpose) -> {
            deliveredTo.add(destination);
            deliveredCodes.add(otp);
        };
        otpService = new TransferOtpService(Fakes.repository(TransferOtpChallengeRepository.class, otps), SHA, delivery);
        service = new AccountServiceImpl(
                Fakes.repository(AccountRepository.class, accounts),
                Fakes.repository(TransactionRepository.class, ledger),
                Fakes.repository(CustomerRepository.class, customers),
                Fakes.repository(BankTransactionRepository.class, bankTx),
                settings,
                otpService,
                Fakes.repository(TransferReviewRepository.class, reviews),
                Fakes.repository(AuditLogRepository.class, audit));
        Fakes.Table<UserActiveSession> sessions = new Fakes.Table<>();
        sessions.on("findByUserId", a -> sessions.all().stream().filter(s -> s.getUserId().equals(a[0])).findFirst());
        auditService = new AuditService(Fakes.repository(AuditLogRepository.class, audit),
                Fakes.repository(UserActiveSessionRepository.class, sessions));
    }

    static User user(Long id, String name) {
        User u = new User();
        u.setId(id);
        u.setUsername(name);
        u.setEmail(name + "@example.com");
        u.setRole(Role.CUSTOMER);
        return u;
    }

    Customer customer(Long id, User u, String name, String phone) {
        Customer c = new Customer();
        set(c, "customerId", id);
        c.setUser(u);
        c.setCustomerName(name);
        c.setPhone(phone);
        customers.save(c);
        return c;
    }

    Account account(Long id, String number, Customer owner, String balance) {
        Account a = new Account();
        a.setId(id);
        a.setAccountNumber(number);
        a.setAccountHolderName(owner.getCustomerName());
        a.setCustomer(owner);
        a.setBalance(new BigDecimal(balance));
        a.setActive(true);
        accounts.save(a);
        set(a, "createdAt", LocalDateTime.now().minusYears(1)); // an established account
        return a;
    }

    /** Pretend an earlier successful transfer to this recipient exists (so it is not "new"). */
    void paidBefore(Account from, Account to) {
        BankTransaction b = new BankTransaction();
        b.setReferenceNumber("BT-OLD-" + bankTx.rows.size());
        b.setFromAccountId(from.getId());
        b.setToAccountId(to.getId());
        b.setTransactionType("TRANSFER");
        b.setStatus("SUCCESS");
        b.setAmount(new BigDecimal("1.00"));
        b.setInitiatedBy(from.getCustomer().getCustomerId());
        bankTx.save(b);
    }

    com.epdcl.webdisplay.service.impl.AccountService.TransferCommand cmd(String amount, String key, String challenge) {
        return new com.epdcl.webdisplay.service.impl.AccountService.TransferCommand(
                raviAcc.getId(), ravi.getCustomerId(), raviUser.getId(), sitaAcc.getId(),
                sitaAcc.getAccountNumber(), new BigDecimal(amount), key, challenge);
    }

    static void set(Object target, String field, Object value) {
        try {
            Field f = target.getClass().getDeclaredField(field);
            f.setAccessible(true);
            f.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
