package com.epdcl.webdisplay.repo;

import com.epdcl.webdisplay.entity.SecurityAlert;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SecurityAlertRepository extends JpaRepository<SecurityAlert, Long> {

    Optional<SecurityAlert> findFirstByAlertTypeAndStatusOrderByIdDesc(String alertType, String status);

    List<SecurityAlert> findByStatusOrderByLastSeenAtDesc(String status);

    List<SecurityAlert> findTop50ByOrderByLastSeenAtDesc();

    long countByStatus(String status);
}
