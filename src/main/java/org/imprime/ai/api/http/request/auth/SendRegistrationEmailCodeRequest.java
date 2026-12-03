package org.imprime.ai.api.http.request.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.Nullable;

@Schema(description = "Solicitação de envio do código de verificação de e-mail para cadastro")
public record SendRegistrationEmailCodeRequest(
        @Schema(description = "Endereço de e-mail a ser verificado", example = "lucas@imprime.ai", requiredMode = Schema.RequiredMode.REQUIRED)
        String email,
        @Schema(description = "Primeiro nome do usuário para personalização do e-mail", example = "Lucas")
        @Nullable String firstName
) {
}
