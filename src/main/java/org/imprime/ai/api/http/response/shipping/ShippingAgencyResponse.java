package org.imprime.ai.api.http.response.shipping;

import java.util.List;

public record ShippingAgencyResponse(
        Integer id,
        String name,
        String initials,
        String addressLine,
        String district,
        String city,
        String state,
        String postalCode,
        String phone,
        Double latitude,
        Double longitude,
        Double distanceKm,
        List<Integer> serviceIds,
        String businessHours
) {
    public ShippingAgencyResponse withDistanceKm(Double newDistanceKm) {
        return new ShippingAgencyResponse(
                id,
                name,
                initials,
                addressLine,
                district,
                city,
                state,
                postalCode,
                phone,
                latitude,
                longitude,
                newDistanceKm,
                serviceIds,
                businessHours
        );
    }
}
