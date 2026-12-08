package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.UserActiveSession;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface UserActiveSessionRepository
        extends JpaRepository<UserActiveSession, Long> {

    Optional<UserActiveSession> findByUserId(Long userId);

    /** Ends the user's session: SessionAuthenticationFilter refuses its next request. */
    @Modifying
    @Query("UPDATE UserActiveSession s SET s.active = false WHERE s.userId = :userId AND s.active = true")
    int deactivateForUser(@Param("userId") Long userId);

    /** Ends every session except one user's (the admin who pressed the button). */
    @Modifying
    @Query("UPDATE UserActiveSession s SET s.active = false WHERE s.userId <> :keepUserId AND s.active = true")
    int deactivateAllExcept(@Param("keepUserId") Long keepUserId);
}
