package org.imprime.ai.api.notification.event;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record ChatOfferDeclinedNotificationEvent(
        UUID chatId,
        String orderGuid,
        String declinedByUserGuid,
        BigDecimal offerAmount,
        String reason,
        List<String> memberGuids
) {
}
