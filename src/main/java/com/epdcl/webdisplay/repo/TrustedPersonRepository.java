package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.TrustedPerson;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface TrustedPersonRepository extends JpaRepository<TrustedPerson, Long> {

    /**
     * A customer's relationships in the given statuses, LOCKED (latest committed
     * data, never a stale snapshot). Always called after the customer row lock.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM TrustedPerson t WHERE t.customerId = :customerId AND t.status IN :statuses ORDER BY t.id DESC")
    List<TrustedPerson> findForCustomerForUpdate(@Param("customerId") Long customerId,
                                                 @Param("statuses") Collection<String> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM TrustedPerson t WHERE t.id = :id")
    Optional<TrustedPerson> findForUpdate(@Param("id") Long id);

    /** Scalar read (no entity loaded): which customer owns a relationship, to take that customer's lock first. */
    @Query("SELECT t.customerId FROM TrustedPerson t WHERE t.id = :id")
    Optional<Long> findCustomerIdById(@Param("id") Long id);

    List<TrustedPerson> findByCustomerIdAndStatusInOrderByIdDesc(Long customerId, Collection<String> statuses);

    List<TrustedPerson> findByTrustedUserIdAndStatusInOrderByIdDesc(Long trustedUserId, Collection<String> statuses);
}
