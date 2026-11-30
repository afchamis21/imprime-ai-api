package org.imprime.ai.api.http.response.maker;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Situação da conta Stripe Connect do maker")
public record StripeConnectStatusResponse(
        @Schema(description = "Se o maker já possui conta conectada criada")
        boolean connected,
        @Schema(description = "Conta habilitada a receber cobranças")
        boolean chargesEnabled,
        @Schema(description = "Conta habilitada a receber repasses")
        boolean payoutsEnabled,
        @Schema(description = "Se o cadastro na Stripe foi enviado")
        boolean detailsSubmitted,
        @Schema(description = "URL do onboarding hospedado da Stripe (apenas na criação do link)")
        String onboardingUrl
) {
}
