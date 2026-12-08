package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.ScheduledJobRun;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/** Every write for a running run presents its lease token (fencing). */
public interface ScheduledJobRunRepository extends JpaRepository<ScheduledJobRun, Long> {

    List<ScheduledJobRun> findTop50ByJobIdOrderByStartedAtDesc(Long jobId);

    List<ScheduledJobRun> findTop50ByOrderByStartedAtDesc();

    List<ScheduledJobRun> findByStatusAndServer(String status, String server);

    /** Runs whose heartbeat stopped before the cutoff (candidates for recovery). */
    List<ScheduledJobRun> findByStatusAndHeartbeatAtBefore(String status, LocalDateTime cutoff);

    /** Is this token still the live owner of the run? */
    long countByIdAndStatusAndLeaseToken(Long id, String status, String leaseToken);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE ScheduledJobRun r SET r.heartbeatAt = :now WHERE r.id = :id AND r.status = 'RUNNING' AND r.leaseToken = :token")
    int heartbeat(@Param("id") Long id, @Param("token") String token, @Param("now") LocalDateTime now);

    /** The owner records its result (fails if the run was taken over). */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE ScheduledJobRun r SET r.status = :status, r.finishedAt = :now, r.message = :message "
            + "WHERE r.id = :id AND r.status = 'RUNNING' AND r.leaseToken = :token")
    int complete(@Param("id") Long id, @Param("token") String token, @Param("status") String status,
                 @Param("now") LocalDateTime now, @Param("message") String message);

    /** Recovery of a dead run: succeeds for one server only, and only if the heartbeat really expired. */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE ScheduledJobRun r SET r.status = 'FAILED', r.finishedAt = :now, r.message = :message "
            + "WHERE r.id = :id AND r.status = 'RUNNING' AND r.leaseToken = :token AND r.heartbeatAt < :cutoff")
    int failExpired(@Param("id") Long id, @Param("token") String token, @Param("cutoff") LocalDateTime cutoff,
                    @Param("now") LocalDateTime now, @Param("message") String message);

    /** After a restart: this server's own old runs (not running here any more). */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE ScheduledJobRun r SET r.status = 'FAILED', r.finishedAt = :now, r.message = :message "
            + "WHERE r.id = :id AND r.status = 'RUNNING' AND r.leaseToken = :token AND r.server = :server")
    int failAfterRestart(@Param("id") Long id, @Param("token") String token, @Param("server") String server,
                         @Param("now") LocalDateTime now, @Param("message") String message);
}
