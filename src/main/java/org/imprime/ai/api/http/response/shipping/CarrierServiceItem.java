package org.imprime.ai.api.http.response.shipping;

public record CarrierServiceItem(
        Integer id,
        String name,
        String type,
        String range
) {
}
