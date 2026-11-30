package org.imprime.ai.api.http.request.payment;

import jakarta.validation.constraints.Size;

public record CreateQuoteCheckoutRequest(
        @Size(max = 64) String shippingQuoteGuid,
        @Size(max = 64) String addressGuid,
        /** {@code pix} ou {@code card}; obrigatório ao criar a sessão (ignorado na consulta de opções). */
        @Size(max = 10) String paymentMethod
) {
    public CreateQuoteCheckoutRequest(String shippingQuoteGuid, String addressGuid) {
        this(shippingQuoteGuid, addressGuid, null);
    }
}
