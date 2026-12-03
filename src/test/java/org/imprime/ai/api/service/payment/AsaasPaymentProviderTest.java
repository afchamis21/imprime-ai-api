package org.imprime.ai.api.service.payment;

import org.imprime.ai.api.config.AsaasProperties;
import org.imprime.ai.api.model.exception.ForbiddenException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.imprime.ai.api.service.payment.PaymentProvider.PaymentState;
import static org.junit.jupiter.api.Assertions.*;

class AsaasPaymentProviderTest {
    private static final String TOKEN = "test-webhook-token";

    @Test
    void authenticatesNotificationAndPreservesPaymentAmountInCents() {
        AsaasProperties config = new AsaasProperties();
        config.setWebhookToken(TOKEN);
        PaymentProvider provider = new AsaasPaymentProvider(config, JsonMapper.builder().build());
        String body = """
                {"id":"event_test","event":"PAYMENT_RECEIVED","payment":{
                  "id":"pay_test","externalReference":"cart-test","value":124.20,"status":"RECEIVED"
                }}
                """;

        assertThrows(ForbiddenException.class, () -> provider.parseWebhookEvent("wrong", body));
        var event = provider.parseWebhookEvent(TOKEN, body);

        assertEquals("pay_test", event.payment().id());
        assertEquals("cart-test", event.payment().reference());
        assertEquals(12420, event.payment().amountCents());
        assertEquals(PaymentState.RECEIVED, event.payment().state());
    }
}
