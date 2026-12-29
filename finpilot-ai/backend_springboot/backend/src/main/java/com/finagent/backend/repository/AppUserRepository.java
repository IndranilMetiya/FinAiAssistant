package com.finagent.backend.repository;

import com.finagent.backend.entity.AppUser;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface AppUserRepository
        extends JpaRepository<AppUser, Long> {

    Optional<AppUser> findByOwnerKey(String ownerKey);

    @Modifying
    @Query(value = """
            INSERT INTO app_users (
                owner_key,
                email,
                name,
                picture,
                role,
                created_at,
                last_seen_at
            )
            VALUES (
                :ownerKey,
                :email,
                :name,
                :picture,
                'USER',
                CURRENT_TIMESTAMP,
                CURRENT_TIMESTAMP
            )
            ON CONFLICT (owner_key)
            DO UPDATE SET
                email = EXCLUDED.email,
                name = EXCLUDED.name,
                picture = EXCLUDED.picture,
                last_seen_at = CURRENT_TIMESTAMP
            """, nativeQuery = true)
    int upsertUser(
            @Param("ownerKey") String ownerKey,
            @Param("email") String email,
            @Param("name") String name,
            @Param("picture") String picture
    );
}