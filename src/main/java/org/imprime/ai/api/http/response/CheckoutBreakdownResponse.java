package org.imprime.ai.api.http.response;

import io.swagger.v3.oas.annotations.media.Schema;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator;

@Schema(description = "Discriminação de valores do checkout (Lei nº 13.455/2017), em centavos de BRL")
public record CheckoutBreakdownResponse(
        @Schema(description = "Método de pagamento", example = "card")
        String paymentMethod,
        @Schema(description = "Subtotal dos produtos", example = "8000")
        long productsCents,
        @Schema(description = "Frete (Melhor Envio)", example = "2000")
        long shippingCents,
        @Schema(description = "Taxa de processamento do pagamento repassada ao comprador", example = "456")
        long processingFeeCents,
        @Schema(description = "Total final a pagar", example = "10456")
        long finalTotalCents
) {
    public static CheckoutBreakdownResponse of(CheckoutPricingCalculator.Breakdown b) {
        return new CheckoutBreakdownResponse(
                b.paymentMethod().apiValue(),
                b.productsCents(),
                b.shippingCents(),
                b.processingFeeCents(),
                b.finalTotalCents()
        );
    }
}
