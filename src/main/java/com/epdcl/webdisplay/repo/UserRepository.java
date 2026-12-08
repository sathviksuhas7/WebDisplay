
package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByUsername(String username);

    /** Accounts an admin has blocked and whose block is still in force. */
    java.util.List<User> findByBlockedUntilAfterOrderByBlockedUntilDesc(java.time.LocalDateTime now);

    boolean existsByUsername(String username);

    boolean existsByEmail(String email);
}
