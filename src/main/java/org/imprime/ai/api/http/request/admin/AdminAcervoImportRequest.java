package org.imprime.ai.api.http.request.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.imprime.ai.api.model.enums.ExternalCatalogSource;

import java.util.List;

@Schema(description = "Itens externos a importar para o acervo. A licença é sempre reverificada no servidor.")
public record AdminAcervoImportRequest(
        @NotEmpty(message = "Selecione ao menos um modelo para importar")
        @Size(max = 50, message = "Importe no máximo 50 modelos por vez")
        List<@Valid Item> items,
        @Schema(description = "Categoria do marketplace (miniatures, home, engineering, tools, nature, toys, fashion, science, parts). Opcional.")
        @Size(max = 80)
        String category
) {
    public record Item(
            @NotNull ExternalCatalogSource source,
            @NotBlank @Size(max = 200) String externalId
    ) {
    }
}
