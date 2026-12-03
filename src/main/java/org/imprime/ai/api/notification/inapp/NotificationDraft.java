package org.imprime.ai.api.notification.inapp;

import lombok.Builder;
import org.springframework.lang.Nullable;

import java.util.Map;

/**
 * Notificação pronta para ser persistida e entregue a um destinatário.
 *
 * @param dedupeKey chave idempotente por destinatário (replays do mesmo evento não duplicam)
 * @param groupKey  quando presente, agrega na notificação não lida de mesmo grupo (incrementa contador)
 */
@Builder
public record NotificationDraft(
        Long recipientUserId,
        String recipientGuid,
        NotificationType type,
        @Nullable NotificationAudience audience,
        String title,
        @Nullable String body,
        @Nullable String actionPath,
        @Nullable String entityType,
        @Nullable String entityGuid,
        @Nullable Long actorUserId,
        @Nullable Map<String, Object> metadata,
        String dedupeKey,
        @Nullable String groupKey
) {
    public NotificationAudience resolvedAudience() {
        return audience != null ? audience : type.getDefaultAudience();
    }
}
