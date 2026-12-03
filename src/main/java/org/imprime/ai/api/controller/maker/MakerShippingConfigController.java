package org.imprime.ai.api.controller.maker;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.http.auth.RequireMaker;
import org.imprime.ai.api.http.request.maker.UpdateMakerShippingSettingsRequest;
import org.imprime.ai.api.http.response.BaseResponse;
import org.imprime.ai.api.http.response.maker.MakerShippingSettingsResponse;
import org.imprime.ai.api.http.response.shipping.ShippingAgencyResponse;
import org.imprime.ai.api.service.MakerShippingConfigService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/maker/shipping-settings")
@RequireMaker
@Tag(name = "Maker — Envios & Transportadoras", description = "Configuração de transportadoras aceitas e pontos de postagem do estúdio")
public class MakerShippingConfigController {
    private final MakerShippingConfigService makerShippingConfigService;

    @Operation(
            summary = "Obter configuração de transportadoras e pontos de postagem do Maker",
            description = "Retorna o catálogo do Melhor Envio mesclado às preferências da loja, com endereço sede e status do ponto selecionado."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Configuração retornada com sucesso"),
            @ApiResponse(responseCode = "401", description = "Token JWT ausente, inválido ou expirado", content = @Content(schema = @Schema(implementation = BaseResponse.class))),
            @ApiResponse(responseCode = "403", description = "Usuário autenticado não possui perfil de Maker", content = @Content(schema = @Schema(implementation = BaseResponse.class)))
    })
    @GetMapping
    public ResponseEntity<BaseResponse<MakerShippingSettingsResponse>> getSettings() {
        return BaseResponse.ok(makerShippingConfigService.getSettings());
    }

    @Operation(
            summary = "Listar pontos de postagem próximos para uma transportadora",
            description = "Consulta as unidades disponíveis no Melhor Envio ordenadas por proximidade do endereço sede do Maker."
    )
    @GetMapping("/agencies")
    public ResponseEntity<BaseResponse<List<ShippingAgencyResponse>>> listAgencies(
            @RequestParam Integer carrierCompanyId,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) Integer serviceId,
            @RequestParam(required = false) String q
    ) {
        return BaseResponse.ok(makerShippingConfigService.searchAgencies(carrierCompanyId, state, city, serviceId, q));
    }

    @Operation(
            summary = "Salvar transportadoras, serviços e pontos de postagem do Maker",
            description = "Valida compatibilidade de serviços e ponto de postagem obrigatório para transportadoras privadas e salva as preferências da loja."
    )
    @PutMapping
    public ResponseEntity<BaseResponse<MakerShippingSettingsResponse>> updateSettings(
            @Valid @RequestBody UpdateMakerShippingSettingsRequest request
    ) {
        return BaseResponse.ok(makerShippingConfigService.updateSettings(request));
    }
}
