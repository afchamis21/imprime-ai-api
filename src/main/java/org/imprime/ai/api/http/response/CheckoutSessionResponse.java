package org.imprime.ai.api.http.response;

import io.swagger.v3.oas.annotations.media.Schema;
import org.imprime.ai.api.service.payment.PaymentProvider.PixCode;

import java.math.BigDecimal;

@Schema(description = "Dados da sessão de pagamento")
public record CheckoutSessionResponse(
        @Schema(description = "Identificador da sessão usado na confirmação do pagamento", example = "cs_test_a1b2c3d4")
        String sessionId,
        @Schema(description = "URL hospedada para pagamento")
        String checkoutUrl,
        @Schema(description = "Estado da sessão: CREATED ou SIMULATED", example = "CREATED")
        String status,
        @Schema(description = "Valor total cobrado na sessão", example = "138.70")
        BigDecimal totalAmount,
        @Schema(description = "Moeda utilizada na sessão", example = "brl")
        String currency,
        @Schema(description = "GUID do pedido criado aguardando pagamento (checkout do carrinho)")
        String orderGuid,
        @Schema(description = "Método de pagamento travado na sessão (`pix` ou `card`)", example = "pix")
        String paymentMethod,
        @Schema(description = "Resumo financeiro recalculado no servidor (checkout do carrinho)")
        CheckoutBreakdownResponse breakdown,
        PixCode pix
) {
    public CheckoutSessionResponse(String sessionId, String checkoutUrl, String status, BigDecimal totalAmount,
                                   String currency, String orderGuid, String paymentMethod, CheckoutBreakdownResponse breakdown) {
        this(sessionId, checkoutUrl, status, totalAmount, currency, orderGuid, paymentMethod, breakdown, null);
    }

    public CheckoutSessionResponse(String sessionId, String checkoutUrl, String status, BigDecimal totalAmount,
                                   String currency) {
        this(sessionId, checkoutUrl, status, totalAmount, currency, null, null, null);
    }
}
