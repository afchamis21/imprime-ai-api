package org.imprime.ai.api.http.response.auth;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "Token de prova de verificação de e-mail para concluir o cadastro")
public record ConfirmRegistrationEmailCodeResponse(
        @Schema(description = "Endereço de e-mail confirmado", example = "lucas@imprime.ai")
        String email,
        @Schema(description = "Token de uso único a ser enviado em POST /auth/register")
        String emailVerificationToken,
        @Schema(description = "Instante de expiração do token de verificação")
        Instant expiresAt
) {
}
