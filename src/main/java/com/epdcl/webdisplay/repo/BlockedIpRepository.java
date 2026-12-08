package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.BlockedIp;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface BlockedIpRepository extends JpaRepository<BlockedIp, String> {

    List<BlockedIp> findByBlockedUntilAfterOrderByBlockedAtDesc(LocalDateTime now);
}
