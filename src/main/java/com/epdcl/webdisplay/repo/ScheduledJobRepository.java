package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.ScheduledJob;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * All "who runs what" decisions are single conditional UPDATEs: they succeed
 * (return 1) for exactly one caller, even with several servers.
 */
public interface ScheduledJobRepository extends JpaRepository<ScheduledJob, Long> {

    List<ScheduledJob> findByEnabledTrueAndNextRunAtLessThanEqual(LocalDateTime now);

    List<ScheduledJob> findAllByOrderByIdAsc();

    /** Claims a due run: the time must be unchanged and nothing may be running. */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE ScheduledJob j SET j.nextRunAt = :next, j.runningToken = :token, j.runningSince = :now, "
            + "j.runningOn = :server WHERE j.id = :id AND j.enabled = true AND j.nextRunAt = :due AND j.runningToken IS NULL")
    int claim(@Param("id") Long id, @Param("due") LocalDateTime due, @Param("next") LocalDateTime next,
              @Param("token") String token, @Param("now") LocalDateTime now, @Param("server") String server);

    /** Moves a missed run on to the next time without running it (only if nothing is running). */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE ScheduledJob j SET j.nextRunAt = :next, j.lastStatus = 'MISSED', j.lastMessage = :message "
            + "WHERE j.id = :id AND j.enabled = true AND j.nextRunAt = :due AND j.runningToken IS NULL")
    int skipMissed(@Param("id") Long id, @Param("due") LocalDateTime due, @Param("next") LocalDateTime next,
                   @Param("message") String message);

    /** Claims a "Run now" (no schedule change). */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE ScheduledJob j SET j.runningToken = :token, j.runningSince = :now, j.runningOn = :server "
            + "WHERE j.id = :id AND j.runningToken IS NULL")
    int claimManual(@Param("id") Long id, @Param("token") String token, @Param("now") LocalDateTime now,
                    @Param("server") String server);

    /** Records the result and releases the job, only if this token still holds it. */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE ScheduledJob j SET j.runningToken = NULL, j.runningSince = NULL, j.runningOn = NULL, "
            + "j.lastRunAt = :at, j.lastStatus = :status, j.lastMessage = :message "
            + "WHERE j.id = :id AND j.runningToken = :token")
    int finish(@Param("id") Long id, @Param("token") String token, @Param("at") LocalDateTime at,
               @Param("status") String status, @Param("message") String message);

    /**
     * Safety net only: releases a job held by a token that has no live run. (The
     * claim and the run row are written in one transaction, so this should not occur.)
     */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE ScheduledJob j SET j.runningToken = NULL, j.runningSince = NULL, j.runningOn = NULL "
            + "WHERE j.runningToken IS NOT NULL AND j.runningSince < :before AND NOT EXISTS "
            + "(SELECT r.id FROM ScheduledJobRun r WHERE r.leaseToken = j.runningToken AND r.status = 'RUNNING')")
    int releaseOrphans(@Param("before") LocalDateTime before);
}
