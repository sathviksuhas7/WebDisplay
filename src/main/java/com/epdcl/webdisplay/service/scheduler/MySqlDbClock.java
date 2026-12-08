package com.epdcl.webdisplay.service.scheduler;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** Reads the database's clock as an exact instant (independent of time-zone settings). */
@Component
public class MySqlDbClock implements DbClock {

    @PersistenceContext
    private EntityManager em;

    @Override
    public LocalDateTime now() {
        Object v = em.createNativeQuery("SELECT UNIX_TIMESTAMP(NOW(6))").getSingleResult();
        BigDecimal seconds = v instanceof BigDecimal b ? b : new BigDecimal(v.toString());
        long whole = seconds.longValue();
        long nanos = seconds.subtract(BigDecimal.valueOf(whole)).movePointRight(9).longValue();
        return LocalDateTime.ofInstant(Instant.ofEpochSecond(whole, nanos), ZoneId.systemDefault())
                .truncatedTo(ChronoUnit.MICROS);
    }
}
