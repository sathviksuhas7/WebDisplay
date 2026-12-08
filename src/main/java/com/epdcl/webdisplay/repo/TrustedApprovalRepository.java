package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.TrustedApproval;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface TrustedApprovalRepository extends JpaRepository<TrustedApproval, Long> {

    Optional<TrustedApproval> findByApprovalId(String approvalId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM TrustedApproval a WHERE a.approvalId = :approvalId")
    Optional<TrustedApproval> findForUpdate(@Param("approvalId") String approvalId);

    /** Newest request of this user for this exact transfer (any status). */
    Optional<TrustedApproval> findFirstByUserIdAndBindingHashOrderByIdDesc(Long userId, String bindingHash);

    List<TrustedApproval> findByTrustedUserIdAndStatusOrderByIdAsc(Long trustedUserId, String status);

    List<TrustedApproval> findTop10ByUserIdOrderByIdDesc(Long userId);

    /** Pending requests of this trusted person not shown to them yet (plain read, no locks). */
    @Query("SELECT a.approvalId FROM TrustedApproval a WHERE a.trustedUserId = :trustedUserId"
            + " AND a.status = 'PENDING' AND a.notifiedAt IS NULL AND a.deadlineAt > :now")
    List<String> findIdsToNotify(@Param("trustedUserId") Long trustedUserId, @Param("now") LocalDateTime now);

    // NOTE: every change to ONE approval row (notify, approve, reject, cancel, use)
    // goes through findForUpdate (unique approval_id index, then the row), so all of
    // them take the row's locks in the same order. A separate UPDATE ... WHERE that
    // MySQL may run through another index took them in the opposite order and
    // caused a real deadlock in the concurrency tests.

    /**
     * A relationship's unused requests, LOCKED (a locking read always sees the
     * latest committed rows, even if this transaction read older data earlier).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM TrustedApproval a WHERE a.relationshipId = :relationshipId"
            + " AND a.status IN ('PENDING', 'APPROVED')")
    List<TrustedApproval> findLiveForUpdate(@Param("relationshipId") Long relationshipId);

    @Modifying
    @Query("UPDATE TrustedApproval a SET a.status = 'EXPIRED'"
            + " WHERE (a.status = 'PENDING' AND a.deadlineAt <= :now)"
            + " OR (a.status = 'APPROVED' AND a.approvedUntil <= :now)")
    int expireDue(@Param("now") LocalDateTime now);

    @Modifying
    @Query("DELETE FROM TrustedApproval a WHERE a.status IN ('EXPIRED', 'CANCELLED') AND a.createdAt < :cutoff")
    int deleteOldClosed(@Param("cutoff") LocalDateTime cutoff);
}
