package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.TrustedDevice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;

public interface TrustedDeviceRepository extends JpaRepository<TrustedDevice, Long> {

    Optional<TrustedDevice> findByTokenHash(String tokenHash);

    @Query("SELECT COUNT(d) FROM TrustedDevice d WHERE d.userId = :userId AND d.expiresAt > :now")
    long countActive(@Param("userId") Long userId, @Param("now") LocalDateTime now);

    @Modifying
    @Query("DELETE FROM TrustedDevice d WHERE d.userId = :userId")
    int deleteAllForUser(@Param("userId") Long userId);

    @Modifying
    @Query("DELETE FROM TrustedDevice d WHERE d.expiresAt < :now")
    int deleteExpired(@Param("now") LocalDateTime now);
}
