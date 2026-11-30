package org.imprime.ai.api.http.response;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Opções de pagamento do checkout de um maker, com valores finais por método e elegibilidade do Pix")
public record CheckoutOptionsResponse(
        @Schema(description = "GUID do maker (vendedor) do checkout")
        String vendorGuid,
        @Schema(description = "Nome do maker")
        String vendorName,
        @Schema(description = "Se o vendedor pode receber o pedido agora (conta ativa, loja não pausada, abaixo do limite)")
        boolean sellerCanSell,
        @Schema(description = "Motivo do bloqueio do vendedor: `PAYMENTS_DISABLED`, `SALES_PAUSED` ou `OPEN_ORDER_LIMIT_REACHED`")
        String sellerBlockReason,
        @Schema(description = "Se o Pix está disponível para este pedido")
        boolean pixAvailable,
        @Schema(description = "Motivo do Pix indisponível (`BEGINNER_LIMIT_EXCEEDED`)")
        String pixUnavailableReason,
        @Schema(description = "Teto do Pix para este vendedor, em centavos (nulo quando não há teto)", example = "8000")
        Long pixMaxCents,
        @Schema(description = "Resumo no Pix")
        CheckoutBreakdownResponse pix,
        @Schema(description = "Resumo no cartão de crédito à vista")
        CheckoutBreakdownResponse card
) {
}
