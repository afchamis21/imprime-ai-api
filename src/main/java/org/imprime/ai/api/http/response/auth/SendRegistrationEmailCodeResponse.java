package org.imprime.ai.api.http.response.auth;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Resposta do envio do código de verificação de e-mail para cadastro")
public record SendRegistrationEmailCodeResponse(
        @Schema(description = "Mensagem informativa sobre o envio do código")
        String message,
        @Schema(description = "Endereço de e-mail normalizado que recebeu o código", example = "lucas@imprime.ai")
        String email,
        @Schema(description = "Validade do código em segundos", example = "600")
        long expiresInSeconds,
        @Schema(description = "Tempo mínimo de espera (cooldown) para reenviar o código em segundos", example = "60")
        long resendAvailableInSeconds
) {
}
