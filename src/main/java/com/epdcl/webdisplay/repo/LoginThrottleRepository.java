package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.LoginThrottle;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface LoginThrottleRepository extends JpaRepository<LoginThrottle, String> {

    /** Creates the row if it does not exist yet; safe when two requests race. */
    @Modifying
    @Query(value = "INSERT INTO login_throttles (username_key, failed_count, lock_count, updated_at) "
            + "VALUES (:key, 0, 0, NOW()) ON DUPLICATE KEY UPDATE username_key = username_key",
            nativeQuery = true)
    int ensureExists(@Param("key") String key);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM LoginThrottle t WHERE t.usernameKey = :key")
    Optional<LoginThrottle> findForUpdate(@Param("key") String key);

    List<LoginThrottle> findByLockedUntilAfterOrderByLockedUntilDesc(LocalDateTime now);

    @Modifying
    @Query("DELETE FROM LoginThrottle t WHERE t.updatedAt < :cutoff "
            + "AND (t.lockedUntil IS NULL OR t.lockedUntil < :now)")
    int deleteStale(@Param("cutoff") LocalDateTime cutoff, @Param("now") LocalDateTime now);
}
