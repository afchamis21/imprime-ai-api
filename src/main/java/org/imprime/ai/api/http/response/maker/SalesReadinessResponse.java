package org.imprime.ai.api.http.response.maker;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

@Schema(description = "Situação do maker para receber pagamentos no checkout (carrinho e chat) e suas pendências")
public record SalesReadinessResponse(
        @Schema(description = "Se compradores conseguem pagar pedidos deste maker agora")
        boolean canReceivePayments,
        @Schema(description = "Se a plataforma está com a Stripe configurada (false = modo simulado de desenvolvimento)")
        boolean stripeEnforced,
        @Schema(description = "Situação da conta Stripe Connect")
        Stripe stripe,
        @Schema(description = "Nível do vendedor: BEGINNER ou VERIFIED")
        String sellerTier,
        @Schema(description = "Entregas concluídas via Melhor Envio sem disputa")
        long deliveredOrders,
        @Schema(description = "Entregas necessárias para virar verificado")
        int verifiedMinDeliveredOrders,
        @Schema(description = "Pedidos em aberto agora")
        long openOrders,
        @Schema(description = "Limite de pedidos em aberto para iniciantes (null quando verificado)")
        Integer maxOpenOrders,
        @Schema(description = "Valor máximo aceito via Pix para iniciantes, em centavos (null quando verificado)")
        Long pixMaxCents,
        @Schema(description = "Pendências e avisos, das bloqueantes para as informativas")
        List<Issue> issues,
        @Schema(description = "Provedor usado para novos checkouts", example = "ASAAS")
        String paymentProvider
) {

    @Schema(description = "Conta Stripe Connect do maker")
    public record Stripe(
            boolean connected,
            boolean chargesEnabled,
            boolean payoutsEnabled,
            boolean detailsSubmitted,
            @Schema(description = "Se a consulta ao vivo na Stripe falhou (dados podem estar desatualizados)")
            boolean syncFailed,
            @Schema(description = "Motivo de desativação informado pela Stripe (requirements.disabled_reason)")
            String disabledReason,
            @Schema(description = "Informações exigidas agora pela Stripe (requirements.currently_due)")
            List<String> currentlyDue,
            @Schema(description = "Informações com prazo vencido (requirements.past_due)")
            List<String> pastDue,
            @Schema(description = "Informações enviadas e em verificação (requirements.pending_verification)")
            List<String> pendingVerification,
            @Schema(description = "Prazo para enviar as informações pendentes")
            Instant currentDeadline
    ) {
    }

    @Schema(description = "Pendência ou aviso")
    public record Issue(
            @Schema(description = "Código estável da pendência", example = "STRIPE_NOT_CONNECTED")
            String code,
            @Schema(description = "BLOCKING impede vendas; WARNING/INFO são informativos")
            String severity,
            @Schema(description = "Detalhes (ex.: campos exigidos pela Stripe, códigos de pedidos atrasados)")
            List<String> details
    ) {
    }
}
