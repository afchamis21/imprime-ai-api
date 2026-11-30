package org.imprime.ai.api.service.payment;

import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.Breakdown;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.PaymentMethod;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.PixBlockReason;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.SellerTier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheckoutPricingCalculatorTest {

    private static final BigDecimal COMMISSION = new BigDecimal("0.10");
    private static final long MAX_ROUNDING_TOLERANCE_CENTS = 1L;

    @ParameterizedTest
    @EnumSource(PaymentMethod.class)
    void netAfterStripeFeeMatchesBaseWithinOneCentForEveryBaseUpToTwentyThousandReais(PaymentMethod method) {
        // Varre todos os centavos de R$ 0,50 a R$ 200,00 e depois em passos até R$ 20.000,00
        for (long b = 50; b <= 2_000_000; b += (b < 20_000 ? 1 : 97)) {
            final long base = b;
            long total = CheckoutPricingCalculator.grossUpCents(base, method);
            long net = total - CheckoutPricingCalculator.stripeFeeCents(total, method);
            long diff = Math.abs(net - base);
            assertTrue(diff <= MAX_ROUNDING_TOLERANCE_CENTS,
                    () -> method + " base=" + base + " total=" + total + " net=" + net);
        }
    }

    @Test
    void cardGrossUpMatchesSpecFormula() {
        // totalCents = Math.round((baseCents + 39) / (1 - 0.0399))
        long base = 10_000; // R$ 100,00
        long expected = Math.round((base + 39) / (1 - 0.0399));
        assertEquals(expected, CheckoutPricingCalculator.grossUpCents(base, PaymentMethod.CARD));
        assertEquals(10_456, expected);
    }

    @Test
    void pixGrossUpMatchesSpecFormula() {
        long base = 10_000;
        long expected = Math.round(base / (1 - 0.0119));
        assertEquals(expected, CheckoutPricingCalculator.grossUpCents(base, PaymentMethod.PIX));
        assertEquals(10_120, expected);
    }

    @Test
    void calculateBuildsBreakdownWithSplitRetainingCommissionAndShipping() {
        Breakdown card = CheckoutPricingCalculator.calculate(8_000, 2_000, PaymentMethod.CARD, COMMISSION);

        assertEquals(10_000, card.baseCents());
        assertEquals(10_456, card.finalTotalCents());
        assertEquals(456, card.processingFeeCents());
        assertEquals(800, card.platformCommissionCents());
        assertEquals(2_800, card.applicationFeeCents());
        assertEquals(card.finalTotalCents(), card.baseCents() + card.processingFeeCents());

        // Maker recebe: total − taxa Stripe − application_fee = produtos − comissão
        long makerNet = card.finalTotalCents()
                - CheckoutPricingCalculator.stripeFeeCents(card.finalTotalCents(), PaymentMethod.CARD)
                - card.applicationFeeCents();
        assertEquals(8_000 - 800, makerNet, 1);
    }

    @Test
    void pixIsAlwaysCheaperThanCardForTheSameBase() {
        for (long base = 50; base <= 500_000; base += 37) {
            assertTrue(CheckoutPricingCalculator.grossUpCents(base, PaymentMethod.PIX)
                    < CheckoutPricingCalculator.grossUpCents(base, PaymentMethod.CARD));
        }
    }

    @Test
    void lineItemsSumExactlyToFinalTotal() {
        Breakdown pix = CheckoutPricingCalculator.calculate(4_990, 1_890, PaymentMethod.PIX, COMMISSION);
        assertEquals(pix.finalTotalCents(), pix.productsCents() + pix.shippingCents() + pix.processingFeeCents());
    }

    @Test
    void digitalOnlyOrderHasNoShippingAndStillValidSplit() {
        Breakdown pix = CheckoutPricingCalculator.calculate(1_500, 0, PaymentMethod.PIX, COMMISSION);
        assertEquals(150, pix.applicationFeeCents());
        assertTrue(pix.applicationFeeCents() < pix.finalTotalCents());
    }

    @ParameterizedTest
    @EnumSource(PaymentMethod.class)
    void applicationFeeIsAlwaysStrictlyBelowFinalTotal(PaymentMethod method) {
        for (long products = 0; products <= 50_000; products += 113) {
            for (long shipping = 0; shipping <= 10_000; shipping += 1_250) {
                if (products + shipping < 50) continue;
                Breakdown b = CheckoutPricingCalculator.calculate(products, shipping, method, COMMISSION);
                assertTrue(b.applicationFeeCents() < b.finalTotalCents());
            }
        }
    }

    @Test
    void rejectsInvalidInputs() {
        assertThrows(IllegalArgumentException.class,
                () -> CheckoutPricingCalculator.calculate(-1, 0, PaymentMethod.CARD, COMMISSION));
        assertThrows(IllegalArgumentException.class,
                () -> CheckoutPricingCalculator.calculate(1_000, 0, null, COMMISSION));
        assertThrows(IllegalArgumentException.class,
                () -> CheckoutPricingCalculator.calculate(1_000, 0, PaymentMethod.CARD, BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class,
                () -> CheckoutPricingCalculator.calculate(10, 0, PaymentMethod.PIX, COMMISSION));
    }

    @Test
    void parsesPaymentMethodStrictly() {
        assertEquals(PaymentMethod.PIX, PaymentMethod.fromApiValue(" PIX "));
        assertEquals(PaymentMethod.CARD, PaymentMethod.fromApiValue("card"));
        assertThrows(IllegalArgumentException.class, () -> PaymentMethod.fromApiValue("boleto"));
        assertThrows(IllegalArgumentException.class, () -> PaymentMethod.fromApiValue(null));
    }

    @Test
    void classifiesSellerTierByDeliveredOrders() {
        assertEquals(SellerTier.BEGINNER, CheckoutPricingCalculator.classifySeller(2, 3));
        assertEquals(SellerTier.VERIFIED, CheckoutPricingCalculator.classifySeller(3, 3));
    }

    @Test
    void beginnerPixAllowedOnlyUpToLimitVerifiedUnlimited() {
        long limit = 8_000;
        assertTrue(CheckoutPricingCalculator.pixEligibility(SellerTier.BEGINNER, 8_000, limit).eligible());

        var blocked = CheckoutPricingCalculator.pixEligibility(SellerTier.BEGINNER, 8_001, limit);
        assertFalse(blocked.eligible());
        assertEquals(PixBlockReason.BEGINNER_LIMIT_EXCEEDED, blocked.reason());

        var verified = CheckoutPricingCalculator.pixEligibility(SellerTier.VERIFIED, 5_000_000, limit);
        assertTrue(verified.eligible());
        assertNull(verified.reason());
    }
}
