package org.imprime.ai.api.notification.inapp;

import org.springframework.lang.Nullable;

/**
 * Payload enviado em {@code /user/queue/notifications}.
 *
 * @param event       {@code notification.created}, {@code notification.read} ou {@code notification.read-all}
 * @param data        notificação criada/atualizada (apenas em {@code notification.created})
 * @param guid        notificação marcada como lida (apenas em {@code notification.read})
 * @param unreadCount contador atualizado para sincronizar o badge entre abas/dispositivos
 */
public record NotificationSocketEvent(
        String event,
        @Nullable UserNotificationResponse data,
        @Nullable String guid,
        long unreadCount
) {
    public static final String CREATED = "notification.created";
    public static final String READ = "notification.read";
    public static final String READ_ALL = "notification.read-all";

    public static NotificationSocketEvent created(UserNotificationResponse data, long unreadCount) {
        return new NotificationSocketEvent(CREATED, data, null, unreadCount);
    }

    public static NotificationSocketEvent read(@Nullable String guid, long unreadCount) {
        return new NotificationSocketEvent(READ, null, guid, unreadCount);
    }

    public static NotificationSocketEvent readAll(long unreadCount) {
        return new NotificationSocketEvent(READ_ALL, null, null, unreadCount);
    }
}
