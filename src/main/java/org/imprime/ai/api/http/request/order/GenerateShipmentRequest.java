package org.imprime.ai.api.http.request.order;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Parâmetros opcionais para geração de etiqueta de envio")
public record GenerateShipmentRequest(
        @Schema(description = "ID do ponto de postagem selecionado especificamente para este pedido")
        Integer agencyId,
        @Schema(description = "UF do ponto de postagem selecionado")
        String agencyState
) {
}
