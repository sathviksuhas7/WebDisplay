package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.TransferReview;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface TransferReviewRepository extends JpaRepository<TransferReview, Long> {

    List<TransferReview> findTop100ByStatusOrderByCreatedAtDesc(String status);

    List<TransferReview> findTop100ByStatusNotOrderByReviewedAtDesc(String status);

    long countByStatus(String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM TransferReview r WHERE r.id = :id")
    Optional<TransferReview> findForUpdate(@Param("id") Long id);
}
