
package com.epdcl.webdisplay.repo;

import java.time.LocalDateTime;
import org.springframework.data.jpa.repository.Modifying;
import com.epdcl.webdisplay.entity.Account;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {

    boolean existsByAccountNumber(String accountNumber);

    Optional<Account> findByAccountNumber(String accountNumber);

    // Find all accounts belonging to a particular customer
    List<Account> findByCustomerCustomerId(Long customerId);

    Optional<Account> findByIdAndCustomerCustomerId(Long id, Long customerId);

    // Lock an account while processing a financial transaction
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM Account a WHERE a.id = :accountId")
    Optional<Account> findByIdForUpdate(@Param("accountId") Long accountId);


    boolean existsByCustomerCustomerId(Long customerId);

    /** Scalar lookup: does not load the entity (see AccountServiceImpl.transfer). */
    @Query("SELECT a.id FROM Account a WHERE a.accountNumber = :accountNumber")
    Optional<Long> findIdByAccountNumber(@Param("accountNumber") String accountNumber);

    List<Account> findByTransfersFrozenTrueOrderByFrozenAtDesc();

    /** Freezes outgoing transfers on one account; returns 1 if it changed, 0 if already frozen. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Account a SET a.transfersFrozen = true, a.frozenReason = :reason, a.frozenAt = :at, "
            + "a.version = a.version + 1 WHERE a.id = :accountId AND a.transfersFrozen = false")
    int freeze(@Param("accountId") Long accountId,
               @Param("reason") String reason,
               @Param("at") LocalDateTime at);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Account a SET a.transfersFrozen = false, a.frozenReason = NULL, a.frozenAt = NULL, "
            + "a.version = a.version + 1 WHERE a.id = :accountId AND a.transfersFrozen = true")
    int unfreeze(@Param("accountId") Long accountId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Account a SET a.frozenReason = :reason WHERE a.id = :accountId AND a.transfersFrozen = true")
    int updateFrozenReason(@Param("accountId") Long accountId, @Param("reason") String reason);
}
