package com.finagent.backend.entity;

import com.finagent.backend.entity.enums.UserRole;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "app_users")
@Getter
@Setter
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 512)
    private String ownerKey;

    @Column(nullable = false, length = 320)
    private String email;

    @Column(length = 255)
    private String name;

    @Column(length = 1024)
    private String picture;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private UserRole role = UserRole.USER;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant lastSeenAt;

    @Column(nullable = false)
    private boolean gmailAllowed;

    /** Whether this user may connect Gmail. An administrator always may. */
    public boolean hasGmailAccess() {
        return gmailAllowed || role == UserRole.SUPER_ADMIN;
    }
}