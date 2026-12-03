package org.imprime.ai.api.http.response.maker;

import io.swagger.v3.oas.annotations.media.Schema;
import org.imprime.ai.api.http.response.shipping.ShippingAgencyResponse;

import java.util.List;

@Schema(description = "Configurações de transportadoras e pontos de postagem do Maker")
public record MakerShippingSettingsResponse(
        OriginAddressSummary originAddress,
        boolean usingDefaultConfig,
        double maxRecommendedDistanceKm,
        boolean melhorEnvioConfigured,
        List<MakerCarrierConfigResponse> carriers
) {
    public record OriginAddressSummary(
            String guid,
            String addressLine1,
            String neighborhood,
            String city,
            String state,
            String zipCode,
            Double latitude,
            Double longitude,
            boolean complete
    ) {
    }

    public record MakerCarrierConfigResponse(
            Integer carrierCompanyId,
            String carrierName,
            String picture,
            boolean requiresAgency,
            boolean enabled,
            List<Integer> enabledServiceIds,
            List<CarrierServiceOption> availableServices,
            ShippingAgencyResponse selectedAgency,
            boolean agencyOutOfRegion,
            String outOfRegionReason
    ) {
    }

    public record CarrierServiceOption(
            Integer id,
            String name,
            String type
    ) {
    }
}
