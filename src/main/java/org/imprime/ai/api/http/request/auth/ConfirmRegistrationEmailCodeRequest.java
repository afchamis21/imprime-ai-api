package org.imprime.ai.api.http.request.auth;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Confirmação do código OTP de 6 dígitos enviado para o e-mail de cadastro")
public record ConfirmRegistrationEmailCodeRequest(
        @Schema(description = "Endereço de e-mail utilizado no envio do código", example = "lucas@imprime.ai", requiredMode = Schema.RequiredMode.REQUIRED)
        String email,
        @Schema(description = "Código numérico de 6 dígitos recebido no e-mail", example = "482913", requiredMode = Schema.RequiredMode.REQUIRED)
        String code
) {
}
