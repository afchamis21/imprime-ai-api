package org.imprime.ai.api.notification.inapp;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * Tipos de notificação in-app. Cada tipo carrega categoria e público padrão.
 */
@Getter
@RequiredArgsConstructor
public enum NotificationType {
    // Chat / negociação
    CHAT_MESSAGE_RECEIVED(NotificationCategory.CHAT, NotificationAudience.ANY),
    CHAT_OFFER_RECEIVED(NotificationCategory.CHAT, NotificationAudience.ANY),
    CHAT_OFFER_DECLINED(NotificationCategory.CHAT, NotificationAudience.ANY),
    QUOTE_ACCEPTED(NotificationCategory.ORDER, NotificationAudience.ANY),

    // Pedidos
    ORDER_PURCHASED(NotificationCategory.ORDER, NotificationAudience.BUYER),
    ORDER_RECEIVED(NotificationCategory.ORDER, NotificationAudience.MAKER),
    ORDER_STATUS_CHANGED(NotificationCategory.ORDER, NotificationAudience.BUYER),
    ORDER_DELIVERED(NotificationCategory.ORDER, NotificationAudience.BUYER),
    ORDER_DELIVERED_MAKER(NotificationCategory.ORDER, NotificationAudience.MAKER),
    ORDER_CANCELLED(NotificationCategory.ORDER, NotificationAudience.ANY),

    // Financeiro
    REFUND_APPROVED(NotificationCategory.PAYMENT, NotificationAudience.ANY),
    REFUND_REJECTED(NotificationCategory.PAYMENT, NotificationAudience.BUYER),
    PAYOUT_UPDATED(NotificationCategory.PAYMENT, NotificationAudience.MAKER),

    // Comunidade
    REVIEW_RECEIVED(NotificationCategory.REVIEW, NotificationAudience.MAKER),
    REVIEW_REPLY_RECEIVED(NotificationCategory.REVIEW, NotificationAudience.ANY),

    // Suporte / disputas
    SUPPORT_TICKET_UPDATED(NotificationCategory.SUPPORT, NotificationAudience.ANY),

    // Moderação
    MODERATION_DECISION(NotificationCategory.MODERATION, NotificationAudience.ANY),

    // Operação maker
    FILAMENT_LOW_STOCK(NotificationCategory.STOCK, NotificationAudience.MAKER);

    private final NotificationCategory category;
    private final NotificationAudience defaultAudience;
}
