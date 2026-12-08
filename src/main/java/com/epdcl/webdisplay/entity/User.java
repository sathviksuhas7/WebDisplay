
package com.epdcl.webdisplay.entity;

import jakarta.persistence.*;

@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String username;

    @Column(unique = true)
    private String email;

    @Column(nullable = false)
    private String password;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Role role = Role.EMPLOYEE;

    @Column(name = "must_change_password", nullable = false)
    private boolean mustChangePassword = false;

    /** Set by an admin during an incident: sign-in refused until this time. */
    @Column(name = "blocked_until")
    private java.time.LocalDateTime blockedUntil;

    @Column(name = "blocked_reason", length = 255)
    private String blockedReason;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public Role getRole() {
        return role;
    }

    public void setRole(Role role) {
        this.role = role;
    }

    public boolean isMustChangePassword() {
        return mustChangePassword;
    }

    public void setMustChangePassword(boolean mustChangePassword) {
        this.mustChangePassword = mustChangePassword;
    }

    public java.time.LocalDateTime getBlockedUntil() { return blockedUntil; }
    public void setBlockedUntil(java.time.LocalDateTime blockedUntil) { this.blockedUntil = blockedUntil; }
    public String getBlockedReason() { return blockedReason; }
    public void setBlockedReason(String blockedReason) { this.blockedReason = blockedReason; }

    /** True while an admin block is in force. */
    public boolean isBlockedAt(java.time.LocalDateTime now) {
        return blockedUntil != null && blockedUntil.isAfter(now);
    }
}
