package org.imprime.ai.api.notification.event;

import java.math.BigDecimal;

/**
 * Publicado quando o saldo de um filamento cruza (para baixo) o limite de estoque baixo configurado.
 */
public record FilamentLowStockNotificationEvent(
        String filamentGuid,
        Long companyId,
        String filamentName,
        String material,
        String colorName,
        BigDecimal stockGrams,
        BigDecimal thresholdGrams
) {
}
