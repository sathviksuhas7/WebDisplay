package com.epdcl.webdisplay.service.scheduler.jobs;

import com.epdcl.webdisplay.service.scheduler.JobContext;
import com.epdcl.webdisplay.service.scheduler.JobType;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** Counts and totals transactions by type for the last N hours (read-only). */
@Component
public class TransactionSummaryJob implements JobType {

    private static final Logger log = LoggerFactory.getLogger("SCHEDULED_REPORT");

    @PersistenceContext
    private EntityManager em;

    @Override public String key() { return "TRANSACTION_SUMMARY"; }
    @Override public String label() { return "Transaction summary report (LOG ONLY)"; }
    @Override public String description() {
        return "LOG ONLY: counts and totals transactions by type for the last N hours and writes the summary to the application log and the run history. Read-only; nothing is sent.";
    }

    @Override
    public List<Param> params() {
        return List.of(new Param("hours", "Period (hours)", "number", true, 4, "1 to 744, e.g. 24 for a daily report"));
    }

    @Override
    public void validate(Map<String, String> params) {
        hours(params);
    }

    @Override
    @Transactional(readOnly = true)
    public String run(Map<String, String> params, JobContext ctx) {
        int hours = hours(params);
        List<Object[]> rows = em.createQuery(
                        "SELECT t.transactionType, COUNT(t), COALESCE(SUM(t.amount), 0) FROM Transaction t "
                                + "WHERE t.transactionDate >= :from GROUP BY t.transactionType ORDER BY t.transactionType",
                        Object[].class)
                .setParameter("from", LocalDateTime.now().minusHours(hours))
                .getResultList();
        if (rows.isEmpty()) {
            ctx.ensureOwner();
            return "No transactions in the last " + hours + " hours.";
        }
        StringBuilder sb = new StringBuilder("Last " + hours + " hours: ");
        long total = 0;
        for (int i = 0; i < rows.size(); i++) {
            Object[] r = rows.get(i);
            total += ((Number) r[1]).longValue();
            sb.append(i == 0 ? "" : "; ").append(r[0]).append(' ').append(r[1])
                    .append(" (Rs ").append(((BigDecimal) r[2]).toPlainString()).append(')');
        }
        String summary = sb.append(". Total ").append(total).append(" transactions.").toString();
        ctx.ensureOwner();
        log.info("TRANSACTION SUMMARY | {}", summary);
        return summary;
    }

    private static int hours(Map<String, String> params) {
        try {
            int h = Integer.parseInt(params.get("hours").trim());
            if (h >= 1 && h <= 744) return h;
        } catch (RuntimeException ignored) {
            // fall through
        }
        throw new IllegalArgumentException("Period must be a whole number of hours from 1 to 744.");
    }
}
