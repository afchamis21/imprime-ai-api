package org.imprime.ai.api.notification.inapp;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Quantidade de notificações não lidas")
public record UnreadNotificationCountResponse(
        @Schema(description = "Total de não lidas", example = "3")
        long count
) {
}
