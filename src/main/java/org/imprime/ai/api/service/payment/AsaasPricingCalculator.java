package org.imprime.ai.api.service.payment;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static org.imprime.ai.api.service.payment.CheckoutPricingCalculator.*;

public final class AsaasPricingCalculator {
    public static final long ASAAS_PIX_FIXED_CENTS = 199;
    public static final BigDecimal ASAAS_CARD_PERCENT = new BigDecimal("0.0299");
    public static final long ASAAS_CARD_FIXED_CENTS = 49;

    private AsaasPricingCalculator() {}

    public static Breakdown calculate(long products, long shipping, PaymentMethod method,
                                      BigDecimal commissionRate, long pixFixedCents) {
        if (products <= 0 || shipping < 0 || method == null || pixFixedCents < 0) {
            throw new IllegalArgumentException("Valores de checkout inválidos");
        }
        long base = Math.addExact(products, shipping);
        long total = switch (method) {
            case PIX -> Math.addExact(base, pixFixedCents);
            case CARD -> BigDecimal.valueOf(Math.addExact(base, ASAAS_CARD_FIXED_CENTS))
                    .divide(BigDecimal.ONE.subtract(ASAAS_CARD_PERCENT), 0, RoundingMode.HALF_UP)
                    .longValueExact();
        };
        long commission = platformCommissionCents(products, commissionRate);
        long fee = total - base;
        if (products == commission) {
            throw new IllegalArgumentException("Split do vendedor deve ser positivo");
        }
        return new Breakdown(method, products, shipping, base, fee, total, commission, total - (products - commission));
    }
}
