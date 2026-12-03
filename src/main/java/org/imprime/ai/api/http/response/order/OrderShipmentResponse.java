package org.imprime.ai.api.http.response.order;

import org.imprime.ai.api.http.response.shipping.ShippingAgencyResponse;

import java.time.Instant;
import java.util.List;

public record OrderShipmentResponse(
        String carrierName,
        String serviceName,
        Integer carrierCompanyId,
        Integer serviceId,
        boolean requiresAgency,
        String trackingCode,
        String trackingStatus,
        String trackingUrl,
        ShippingAgencyResponse dropoffAgency,
        List<ShipmentPackageResponse> packages
) {
    public OrderShipmentResponse(
            String carrierName,
            String serviceName,
            String trackingCode,
            String trackingStatus,
            String trackingUrl,
            List<ShipmentPackageResponse> packages
    ) {
        this(carrierName, serviceName, null, null, false, trackingCode, trackingStatus, trackingUrl, null, packages);
    }

    public record ShipmentPackageResponse(
            String guid,
            String status,
            Integer packageNumber,
            Instant labelExpiresAt,
            String lastError
    ) {
        public ShipmentPackageResponse(String guid, String status, Integer packageNumber, Instant labelExpiresAt) {
            this(guid, status, packageNumber, labelExpiresAt, null);
        }
    }
}
