package org.imprime.ai.api.notification.security;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;

@Repository
public interface RegistrationEmailVerificationRepository extends JpaRepository<RegistrationEmailVerification, Long> {

    Optional<RegistrationEmailVerification> findTopByEmailOrderByCreatedAtDesc(String email);

    Optional<RegistrationEmailVerification> findTopByEmailAndInvalidatedAtIsNullAndConsumedAtIsNullOrderByCreatedAtDesc(
            String email
    );

    Optional<RegistrationEmailVerification> findByVerificationTokenHash(String verificationTokenHash);

    long countByEmailAndCreatedAtAfter(String email, Instant since);

    @Modifying
    @Query("""
            UPDATE RegistrationEmailVerification r
               SET r.invalidatedAt = :now
             WHERE r.email = :email
               AND r.invalidatedAt IS NULL
               AND r.consumedAt IS NULL
            """)
    int invalidatePendingByEmail(String email, Instant now);

    @Modifying
    @Query("""
            UPDATE RegistrationEmailVerification r
               SET r.consumedAt = :now
             WHERE r.id = :id
               AND r.consumedAt IS NULL
               AND r.invalidatedAt IS NULL
            """)
    int markConsumedIfUnused(Long id, Instant now);

    @Modifying
    @Query("""
            DELETE FROM RegistrationEmailVerification r
             WHERE r.createdAt < :cutoff
               AND (
                    r.consumedAt IS NOT NULL
                 OR r.invalidatedAt IS NOT NULL
                 OR (r.verificationTokenExpiresAt IS NOT NULL AND r.verificationTokenExpiresAt < :now)
                 OR (r.verifiedAt IS NULL AND r.codeExpiresAt < :now)
               )
            """)
    int deleteExpiredOrConsumedBefore(Instant cutoff, Instant now);
}
