package org.imprime.ai.api.service.payment;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.imprime.ai.api.service.payment.CheckoutPricingCalculator.PaymentMethod;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AsaasPricingCalculatorTest {
    private static final BigDecimal COMMISSION = new BigDecimal("0.10");

    @ParameterizedTest
    @CsvSource({
            "PIX, 10000, 2000, 199, 12199, 199, 1000, 9000, 3199",
            "PIX, 10000, 2000, 99, 12099, 99, 1000, 9000, 3099",
            "CARD, 10000, 2000, 199, 12420, 420, 1000, 9000, 3420",
            "CARD, 10005, 0, 199, 10364, 359, 1001, 9004, 1360",
            "PIX, 999, 1, 199, 1199, 199, 100, 899, 300"
    })
    void calculatesGrossUpAndFixedSplitInCents(PaymentMethod method, long products, long shipping, long pixFee,
                                               long total, long fee, long commission, long seller, long marketplace) {
        var pricing = AsaasPricingCalculator.calculate(products, shipping, method, COMMISSION, pixFee);

        assertEquals(products + shipping, pricing.baseCents());
        assertEquals(total, pricing.finalTotalCents());
        assertEquals(fee, pricing.processingFeeCents());
        assertEquals(commission, pricing.platformCommissionCents());
        assertEquals(seller, pricing.productsCents() - pricing.platformCommissionCents());
        assertEquals(marketplace, pricing.applicationFeeCents());
        assertEquals(total, seller + marketplace);
    }

    @Test
    void rejectsInvalidAmountsAndOverflow() {
        assertThrows(IllegalArgumentException.class,
                () -> AsaasPricingCalculator.calculate(0, 100, PaymentMethod.PIX, COMMISSION, 199));
        assertThrows(IllegalArgumentException.class,
                () -> AsaasPricingCalculator.calculate(1_000, -1, PaymentMethod.CARD, COMMISSION, 199));
        assertThrows(ArithmeticException.class,
                () -> AsaasPricingCalculator.calculate(Long.MAX_VALUE, 1, PaymentMethod.PIX, COMMISSION, 199));
    }
}
