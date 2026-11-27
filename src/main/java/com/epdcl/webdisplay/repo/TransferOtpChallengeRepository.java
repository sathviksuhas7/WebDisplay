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
    @Query("DELETE FROM TransferOtpChallenge c WHERE c.userId = :userId AND c.usedAt IS NULL")
    int deleteUnusedForUser(@Param("userId") Long userId);

    @Modifying
    @Query("DELETE FROM TransferOtpChallenge c WHERE c.expiresAt < :cutoff")
    int deleteExpiredBefore(@Param("cutoff") LocalDateTime cutoff);
}
