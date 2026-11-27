
package com.epdcl.webdisplay.repo;

import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import java.math.BigDecimal;
import com.epdcl.webdisplay.entity.Transaction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.time.LocalDateTime;

public interface TransactionRepository
        extends JpaRepository<Transaction, Long> {

    List<Transaction> findByAccount_IdOrderByTransactionDateDesc(
            Long accountId);

    List<Transaction> findByAccount_IdAndTransactionDateBetweenOrderByTransactionDateDesc(
            Long accountId, LocalDateTime from, LocalDateTime to);

    /** Total of one entry type since a moment; null when there are none (callers use Money.of). */
    @Query("SELECT SUM(t.amount) FROM Transaction t "
            + "WHERE t.account.id = :accountId AND t.transactionType = :type AND t.transactionDate >= :from")
    BigDecimal sumAmountSince(@Param("accountId") Long accountId,
                              @Param("type") String type,
                              @Param("from") LocalDateTime from);

    long countByAccount_IdAndTransactionTypeAndTransactionDateAfter(
            Long accountId, String transactionType, LocalDateTime after);
}
