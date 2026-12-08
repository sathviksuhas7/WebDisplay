package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.ScamCheck;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface ScamCheckRepository extends JpaRepository<ScamCheck, Long> {

    Optional<ScamCheck> findByCheckId(String checkId);

    /** An unexpired check of this user for this exact transfer, in the given status. */
    Optional<ScamCheck> findFirstByUserIdAndBindingHashAndStatusAndExpiresAtAfterOrderByIdDesc(
            Long userId, String bindingHash, String status, LocalDateTime now);

    /**
     * Only the sender account id, read WITHOUT a lock and without loading the
     * entity. Used to take the sender-account lock first (lock order: sender
     * account, then check row), before the check row itself is locked.
     */
    @Query("SELECT c.senderAccountId FROM ScamCheck c WHERE c.checkId = :checkId AND c.userId = :userId")
    Optional<Long> findSenderAccountId(@Param("checkId") String checkId, @Param("userId") Long userId);

    @Query("SELECT c.customerId FROM ScamCheck c WHERE c.checkId = :checkId AND c.userId = :userId")
    Optional<Long> findCustomerId(@Param("checkId") String checkId, @Param("userId") Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM ScamCheck c WHERE c.checkId = :checkId")
    Optional<ScamCheck> findForUpdate(@Param("checkId") String checkId);

    /**
     * Uses up a PASSED check inside the transfer transaction. Exactly one row
     * changes, or the check is not valid for this transfer. If the transfer
     * rolls back afterwards, the check is not used up.
     */
    @Modifying
    @Query("UPDATE ScamCheck c SET c.usedAt = :now WHERE c.checkId = :checkId AND c.userId = :userId"
            + " AND c.bindingHash = :binding AND c.status = 'PASSED' AND c.usedAt IS NULL AND c.expiresAt > :now")
    int consume(@Param("checkId") String checkId, @Param("userId") Long userId,
                @Param("binding") String binding, @Param("now") LocalDateTime now);

    /** BLOCKED checks are kept: their alerts point to them. */
    @Modifying
    @Query("DELETE FROM ScamCheck c WHERE c.status IN ('PENDING', 'PASSED') AND c.expiresAt < :cutoff")
    int deleteExpiredBefore(@Param("cutoff") LocalDateTime cutoff);
}
