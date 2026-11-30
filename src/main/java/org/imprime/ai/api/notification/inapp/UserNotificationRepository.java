package org.imprime.ai.api.notification.inapp;

import org.imprime.ai.api.model.enums.StatusCd;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface UserNotificationRepository extends JpaRepository<UserNotification, Long> {

    /**
     * Insere uma notificação de forma idempotente. Retorna o ID criado ou lista vazia se a
     * {@code dedupe_key} já existir para o destinatário (ex.: replay de webhook).
     */
    @Query(value = """
            INSERT INTO user_notification (
                recipient_user_id, type, category, audience, title, body, action_path,
                entity_type, entity_guid, actor_user_id, metadata, dedupe_key, group_key, group_count,
                occurred_at, guid, status, create_dt, create_user, update_dt, update_user
            )
            VALUES (
                :recipientUserId, :type, :category, :audience, :title, :body, :actionPath,
                :entityType, :entityGuid, :actorUserId, CAST(:metadata AS jsonb), :dedupeKey, NULL, 1,
                :now, :guid, 'A', :now, 'SYSTEM', :now, 'SYSTEM'
            )
            ON CONFLICT (recipient_user_id, dedupe_key) DO NOTHING
            RETURNING user_notification_id
            """, nativeQuery = true)
    List<Long> insertIgnoringDuplicates(
            @Param("recipientUserId") Long recipientUserId,
            @Param("type") String type,
            @Param("category") String category,
            @Param("audience") String audience,
            @Param("title") String title,
            @Param("body") String body,
            @Param("actionPath") String actionPath,
            @Param("entityType") String entityType,
            @Param("entityGuid") String entityGuid,
            @Param("actorUserId") Long actorUserId,
            @Param("metadata") String metadata,
            @Param("dedupeKey") String dedupeKey,
            @Param("guid") String guid,
            @Param("now") Instant now
    );

    /**
     * Cria ou incrementa a notificação agrupada ainda não lida (ex.: mensagens de um mesmo chat).
     * O índice único parcial {@code uq_user_notification_open_group} garante atomicidade sob concorrência.
     */
    @Query(value = """
            INSERT INTO user_notification (
                recipient_user_id, type, category, audience, title, body, action_path,
                entity_type, entity_guid, actor_user_id, metadata, dedupe_key, group_key, group_count,
                occurred_at, guid, status, create_dt, create_user, update_dt, update_user
            )
            VALUES (
                :recipientUserId, :type, :category, :audience, :title, :body, :actionPath,
                :entityType, :entityGuid, :actorUserId, CAST(:metadata AS jsonb), :dedupeKey, :groupKey, 1,
                :now, :guid, 'A', :now, 'SYSTEM', :now, 'SYSTEM'
            )
            ON CONFLICT (recipient_user_id, group_key)
                WHERE group_key IS NOT NULL AND read_at IS NULL AND status = 'A'
            DO UPDATE SET
                group_count   = user_notification.group_count + 1,
                type          = EXCLUDED.type,
                title         = EXCLUDED.title,
                body          = EXCLUDED.body,
                action_path   = EXCLUDED.action_path,
                actor_user_id = EXCLUDED.actor_user_id,
                metadata      = EXCLUDED.metadata,
                occurred_at   = EXCLUDED.occurred_at,
                update_dt     = EXCLUDED.update_dt
            RETURNING user_notification_id
            """, nativeQuery = true)
    List<Long> upsertGrouped(
            @Param("recipientUserId") Long recipientUserId,
            @Param("type") String type,
            @Param("category") String category,
            @Param("audience") String audience,
            @Param("title") String title,
            @Param("body") String body,
            @Param("actionPath") String actionPath,
            @Param("entityType") String entityType,
            @Param("entityGuid") String entityGuid,
            @Param("actorUserId") Long actorUserId,
            @Param("metadata") String metadata,
            @Param("dedupeKey") String dedupeKey,
            @Param("groupKey") String groupKey,
            @Param("guid") String guid,
            @Param("now") Instant now
    );

    @Query("""
            SELECT n FROM UserNotification n
            WHERE n.recipientUserId = :userId
              AND n.status = :status
              AND (:unreadOnly = false OR n.readAt IS NULL)
              AND (:category IS NULL OR n.category = :category)
            ORDER BY n.occurredAt DESC, n.id DESC
            """)
    Page<UserNotification> findFeed(
            @Param("userId") Long userId,
            @Param("status") StatusCd status,
            @Param("unreadOnly") boolean unreadOnly,
            @Param("category") NotificationCategory category,
            Pageable pageable
    );

    long countByRecipientUserIdAndStatusAndReadAtIsNull(Long recipientUserId, StatusCd status);

    Optional<UserNotification> findByGuidAndRecipientUserIdAndStatus(String guid, Long recipientUserId, StatusCd status);

    @Modifying
    @Query("""
            UPDATE UserNotification n
               SET n.readAt = :now, n.updateDt = :now
             WHERE n.recipientUserId = :userId
               AND n.status = :status
               AND n.readAt IS NULL
               AND (:category IS NULL OR n.category = :category)
            """)
    int markAllAsRead(
            @Param("userId") Long userId,
            @Param("status") StatusCd status,
            @Param("category") NotificationCategory category,
            @Param("now") Instant now
    );

    /**
     * Marca como lidas as notificações ligadas a uma entidade (ex.: ao abrir o chat correspondente).
     */
    @Modifying
    @Query("""
            UPDATE UserNotification n
               SET n.readAt = :now, n.updateDt = :now
             WHERE n.recipientUserId = :userId
               AND n.status = :status
               AND n.readAt IS NULL
               AND n.entityType = :entityType
               AND n.entityGuid = :entityGuid
            """)
    int markEntityAsRead(
            @Param("userId") Long userId,
            @Param("status") StatusCd status,
            @Param("entityType") String entityType,
            @Param("entityGuid") String entityGuid,
            @Param("now") Instant now
    );

    @Modifying
    @Query(value = """
            UPDATE user_notification
               SET status = 'I', update_dt = :now, update_user = 'SYSTEM'
             WHERE status = 'A'
               AND read_at IS NOT NULL
               AND read_at < :cutoff
            """, nativeQuery = true)
    int archiveReadBefore(@Param("cutoff") Instant cutoff, @Param("now") Instant now);
}
