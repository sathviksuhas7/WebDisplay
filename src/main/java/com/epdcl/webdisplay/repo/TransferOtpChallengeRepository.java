package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.TransferOtpChallenge;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface TransferOtpChallengeRepository extends JpaRepository<TransferOtpChallenge, Long> {

    Optional<TransferOtpChallenge> findByChallengeId(String challengeId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM TransferOtpChallenge c WHERE c.challengeId = :challengeId")
    Optional<TransferOtpChallenge> findForUpdate(@Param("challengeId") String challengeId);

    /** Only the newest unused code of a user is valid. */
    @Modifying
    // TrustCircle approval codes (binding starts with upper-case "TC") are kept:
    // issuing a transfer code must never invalidate an approval code, or vice versa.
    @Query("DELETE FROM TransferOtpChallenge c WHERE c.userId = :userId AND c.usedAt IS NULL AND c.bindingHash NOT LIKE 'TC%'")
    int deleteUnusedForUser(@Param("userId") Long userId);

    /** Replaces only earlier unused codes for the SAME purpose (binding), e.g. a TrustCircle "send code again". */
    @Modifying
    @Query("DELETE FROM TransferOtpChallenge c WHERE c.userId = :userId AND c.bindingHash = :binding AND c.usedAt IS NULL")
    int deleteUnusedForUserAndBinding(@Param("userId") Long userId, @Param("binding") String binding);

    @Modifying
    @Query("DELETE FROM TransferOtpChallenge c WHERE c.expiresAt < :cutoff")
    int deleteExpiredBefore(@Param("cutoff") LocalDateTime cutoff);
}
