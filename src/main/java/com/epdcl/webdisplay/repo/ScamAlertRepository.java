package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.ScamAlert;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ScamAlertRepository extends JpaRepository<ScamAlert, Long> {

    /** Alerts that currently restrict this customer's transfers. */
    List<ScamAlert> findByCustomerIdAndStatusAndCoolingUntilAfter(Long customerId, String status, LocalDateTime now);

    List<ScamAlert> findTop100ByStatusOrderByCreatedAtDesc(String status);

    List<ScamAlert> findTop100ByStatusNotOrderByReviewedAtDesc(String status);

    long countByStatus(String status);

    Optional<ScamAlert> findByCheckId(String checkId);

    @Query("SELECT a.senderAccountId FROM ScamAlert a WHERE a.id = :id")
    Optional<Long> findSenderAccountId(@Param("id") Long id);

    @Query("SELECT a.customerId FROM ScamAlert a WHERE a.id = :id")
    Optional<Long> findCustomerId(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM ScamAlert a WHERE a.id = :id")
    Optional<ScamAlert> findForUpdate(@Param("id") Long id);
}
