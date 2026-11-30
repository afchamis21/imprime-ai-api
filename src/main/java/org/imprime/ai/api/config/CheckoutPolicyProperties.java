package org.imprime.ai.api.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;

/**
 * Regras configuráveis do checkout do carrinho (antifraude Pix, comissão e TTL da sessão).
 * As taxas da Stripe ficam centralizadas em {@code CheckoutPricingCalculator}.
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "imprime.ai.checkout")
public class CheckoutPolicyProperties {
    /** Comissão do marketplace sobre o valor dos produtos. */
    private BigDecimal commissionRate = new BigDecimal("0.10");
    /** Pedidos entregues (Melhor Envio) sem disputa para o vendedor passar a "verificado". */
    private int verifiedMinDeliveredOrders = 3;
    /** Teto do Pix para vendedores iniciantes, em centavos (R$ 80,00). */
    private long beginnerPixMaxCents = 8_000L;
    /** Limite de pedidos simultâneos em aberto para vendedores iniciantes. */
    private int beginnerMaxOpenOrders = 3;
    /** Validade da sessão de Checkout (mínimo aceito pela Stripe: 30 min). */
    private int sessionTtlMinutes = 30;
    /** Pausa automaticamente vendas quando há pedido pago com atraso crítico de postagem. */
    private boolean autoPauseOnCriticalSla = true;
}
