package org.imprime.ai.api.http.request.maker;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.util.List;

@Schema(description = "Atualização das transportadoras, serviços e pontos de postagem do Maker")
public record UpdateMakerShippingSettingsRequest(
        @NotNull(message = "A lista de transportadoras é obrigatória")
        @Valid
        List<CarrierSettingInput> carriers
) {
    public record CarrierSettingInput(
            @NotNull(message = "O ID da transportadora é obrigatório")
            Integer carrierCompanyId,
            boolean enabled,
            List<Integer> enabledServiceIds,
            Integer agencyId,
            String agencyState
    ) {
    }
}
