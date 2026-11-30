package org.imprime.ai.api.http.response;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Situação do pagamento de um pedido de proposta após o retorno da Stripe")
public record QuotePaymentStatusResponse(
        @Schema(description = "`PAID` confirmado; `PENDING` enquanto o Pix aguarda compensação; `CANCELLED` se a sessão expirou/falhou", example = "PAID")
        String paymentStatus
) {
}
