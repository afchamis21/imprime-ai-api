package org.imprime.ai.api.notification.inapp;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.imprime.ai.api.model.base.Auditable;

import java.time.Instant;

@Getter
@Setter
@Entity
@Table(name = "user_notification")
public class UserNotification extends Auditable {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "user_notification_id", nullable = false)
    private Long id;

    @Column(name = "recipient_user_id", nullable = false)
    private Long recipientUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 60)
    private NotificationType type;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 30)
    private NotificationCategory category;

    @Enumerated(EnumType.STRING)
    @Column(name = "audience", nullable = false, length = 10)
    private NotificationAudience audience;

    @Column(name = "title", nullable = false, length = 160)
    private String title;

    @Column(name = "body", length = 500)
    private String body;

    @Column(name = "action_path", length = 500)
    private String actionPath;

    @Column(name = "entity_type", length = 30)
    private String entityType;

    @Column(name = "entity_guid", length = 64)
    private String entityGuid;

    @Column(name = "actor_user_id")
    private Long actorUserId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata", nullable = false, columnDefinition = "jsonb")
    private String metadataJson = "{}";

    @Column(name = "dedupe_key", nullable = false, length = 180)
    private String dedupeKey;

    @Column(name = "group_key", length = 180)
    private String groupKey;

    @Column(name = "group_count", nullable = false)
    private Integer groupCount = 1;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "read_at")
    private Instant readAt;

    @Transient
    public boolean isRead() {
        return readAt != null;
    }
}
