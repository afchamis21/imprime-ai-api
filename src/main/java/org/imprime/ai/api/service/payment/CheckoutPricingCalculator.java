package org.imprime.ai.api.service.payment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;

/**
 * Cálculo financeiro puro (sem I/O) do checkout do carrinho com Stripe Connect — Direct Charges.
 *
 * <p>Todos os valores são centavos inteiros. A taxa da Stripe é cobrada da conta conectada (maker); para que o
 * maker receba exatamente o valor base (produtos + frete), a taxa é repassada ao comprador via <em>gross-up</em>:
 * {@code total = round((base + fixo) / (1 - percentual))}. Depois que a Stripe desconta
 * {@code round(total × percentual) + fixo}, o líquido volta a ser {@code base} (±1 centavo de arredondamento).</p>
 *
 * <p>O {@code application_fee_amount} retém para a plataforma a comissão sobre os produtos e o frete
 * (a etiqueta Melhor Envio é comprada pela conta da plataforma).</p>
 */
public final class CheckoutPricingCalculator {

    // ── Taxas oficiais Stripe Brasil (atualize aqui quando a Stripe mudar a tabela) ──────────────────
    public static final BigDecimal STRIPE_PIX_PERCENT = new BigDecimal("0.0119");
    public static final long STRIPE_PIX_FIXED_CENTS = 0L;
    public static final BigDecimal STRIPE_CARD_PERCENT = new BigDecimal("0.0399");
    public static final long STRIPE_CARD_FIXED_CENTS = 39L;

    /** Valor mínimo aceito pela Stripe para cobranças em BRL. */
    public static final long STRIPE_MIN_CHARGE_CENTS = 50L;

    private CheckoutPricingCalculator() {
    }

    public enum PaymentMethod {
        PIX("pix", STRIPE_PIX_PERCENT, STRIPE_PIX_FIXED_CENTS),
        CARD("card", STRIPE_CARD_PERCENT, STRIPE_CARD_FIXED_CENTS);

        private final String apiValue;
        private final BigDecimal stripePercent;
        private final long stripeFixedCents;

        PaymentMethod(String apiValue, BigDecimal stripePercent, long stripeFixedCents) {
            this.apiValue = apiValue;
            this.stripePercent = stripePercent;
            this.stripeFixedCents = stripeFixedCents;
        }

        public String apiValue() {
            return apiValue;
        }

        public BigDecimal stripePercent() {
            return stripePercent;
        }

        public long stripeFixedCents() {
            return stripeFixedCents;
        }

        /** Aceita apenas {@code "pix"} ou {@code "card"} (case-insensitive); qualquer outro valor é inválido. */
        public static PaymentMethod fromApiValue(String raw) {
            if (raw == null) {
                throw new IllegalArgumentException("paymentMethod é obrigatório");
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            for (PaymentMethod method : values()) {
                if (method.apiValue.equals(normalized)) {
                    return method;
                }
            }
            throw new IllegalArgumentException("paymentMethod inválido: " + raw);
        }
    }

    public enum SellerTier {
        BEGINNER,
        VERIFIED
    }

    public enum PixBlockReason {
        /** Vendedor iniciante e total no Pix acima do teto permitido. */
        BEGINNER_LIMIT_EXCEEDED
    }

    public record PixEligibility(boolean eligible, PixBlockReason reason) {
        public static PixEligibility allowed() {
            return new PixEligibility(true, null);
        }

        public static PixEligibility blocked(PixBlockReason reason) {
            return new PixEligibility(false, reason);
        }
    }

    public record Breakdown(
            PaymentMethod paymentMethod,
            long productsCents,
            long shippingCents,
            long baseCents,
            long processingFeeCents,
            long finalTotalCents,
            long platformCommissionCents,
            long applicationFeeCents
    ) {
    }

    /** Taxa que a Stripe desconta da conta conectada sobre o valor cobrado. */
    public static long stripeFeeCents(long chargedCents, PaymentMethod method) {
        requireNonNegative(chargedCents, "chargedCents");
        long percentPart = BigDecimal.valueOf(chargedCents)
                .multiply(method.stripePercent())
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();
        return percentPart + method.stripeFixedCents();
    }

    /** Gross-up: valor a cobrar para que, após a taxa da Stripe, sobre {@code baseCents}. */
    public static long grossUpCents(long baseCents, PaymentMethod method) {
        requireNonNegative(baseCents, "baseCents");
        if (baseCents == 0) {
            return 0;
        }
        BigDecimal divisor = BigDecimal.ONE.subtract(method.stripePercent());
        return BigDecimal.valueOf(baseCents + method.stripeFixedCents())
                .divide(divisor, 0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    public static long platformCommissionCents(long productsCents, BigDecimal commissionRate) {
        requireNonNegative(productsCents, "productsCents");
        if (commissionRate == null || commissionRate.signum() < 0 || commissionRate.compareTo(BigDecimal.ONE) >= 0) {
            throw new IllegalArgumentException("commissionRate deve estar em [0, 1)");
        }
        return BigDecimal.valueOf(productsCents)
                .multiply(commissionRate)
                .setScale(0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    /**
     * Calcula o resumo financeiro completo do checkout.
     *
     * @throws IllegalArgumentException se os valores forem inválidos ou se a retenção da plataforma não for
     *                                  estritamente menor que o total cobrado.
     */
    public static Breakdown calculate(
            long productsCents,
            long shippingCents,
            PaymentMethod method,
            BigDecimal commissionRate
    ) {
        requireNonNegative(productsCents, "productsCents");
        requireNonNegative(shippingCents, "shippingCents");
        if (method == null) {
            throw new IllegalArgumentException("paymentMethod é obrigatório");
        }
        long baseCents = Math.addExact(productsCents, shippingCents);
        if (baseCents <= 0) {
            throw new IllegalArgumentException("O valor base do pedido deve ser positivo");
        }

        long finalTotalCents = grossUpCents(baseCents, method);
        long processingFeeCents = finalTotalCents - baseCents;
        long commissionCents = platformCommissionCents(productsCents, commissionRate);
        long applicationFeeCents = Math.addExact(commissionCents, shippingCents);

        if (finalTotalCents < STRIPE_MIN_CHARGE_CENTS) {
            throw new IllegalArgumentException("Total abaixo do mínimo aceito pela Stripe");
        }
        if (applicationFeeCents >= finalTotalCents) {
            throw new IllegalArgumentException("application_fee_amount deve ser menor que o total cobrado");
        }

        return new Breakdown(
                method,
                productsCents,
                shippingCents,
                baseCents,
                processingFeeCents,
                finalTotalCents,
                commissionCents,
                applicationFeeCents
        );
    }

    public static SellerTier classifySeller(long deliveredOrdersWithoutDispute, int verifiedMinDeliveredOrders) {
        return deliveredOrdersWithoutDispute >= verifiedMinDeliveredOrders ? SellerTier.VERIFIED : SellerTier.BEGINNER;
    }

    /**
     * Regra antifraude do Pix: vendedor verificado tem Pix liberado sem teto; iniciante só até
     * {@code beginnerPixMaxCents} (comparado ao total cobrado no Pix).
     */
    public static PixEligibility pixEligibility(SellerTier tier, long pixFinalTotalCents, long beginnerPixMaxCents) {
        if (tier == SellerTier.VERIFIED) {
            return PixEligibility.allowed();
        }
        return pixFinalTotalCents <= beginnerPixMaxCents
                ? PixEligibility.allowed()
                : PixEligibility.blocked(PixBlockReason.BEGINNER_LIMIT_EXCEEDED);
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " não pode ser negativo");
        }
    }
}
