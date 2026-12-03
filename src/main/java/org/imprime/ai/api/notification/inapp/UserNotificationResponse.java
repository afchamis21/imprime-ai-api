package org.imprime.ai.api.notification.inapp;

import tools.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "Notificação in-app exibida no sino da navbar")
public record UserNotificationResponse(
        @Schema(description = "Identificador público da notificação")
        String guid,
        @Schema(description = "Tipo da notificação", example = "ORDER_STATUS_CHANGED")
        NotificationType type,
        @Schema(description = "Categoria para ícone/filtro", example = "ORDER")
        NotificationCategory category,
        @Schema(description = "Papel do destinatário no contexto", example = "BUYER")
        NotificationAudience audience,
        @Schema(description = "Título curto")
        String title,
        @Schema(description = "Texto complementar")
        String body,
        @Schema(description = "Rota do frontend para redirecionamento", example = "/profile?tab=purchases&orderGuid=...")
        String actionPath,
        @Schema(description = "Tipo da entidade relacionada", example = "ORDER")
        String entityType,
        @Schema(description = "Identificador da entidade relacionada")
        String entityGuid,
        @Schema(description = "Quantidade de eventos agregados nesta notificação", example = "1")
        int groupCount,
        @Schema(description = "Metadados livres (código do pedido, status, valores)")
        JsonNode metadata,
        @Schema(description = "Momento do último evento")
        Instant occurredAt,
        @Schema(description = "Momento em que foi lida (nulo se não lida)")
        Instant readAt,
        @Schema(description = "Indica se já foi lida")
        boolean read
) {
}
