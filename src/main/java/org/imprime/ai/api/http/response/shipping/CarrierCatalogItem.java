package org.imprime.ai.api.http.response.shipping;

import java.util.List;

public record CarrierCatalogItem(
        Integer companyId,
        String name,
        String picture,
        boolean requiresAgency,
        List<CarrierServiceItem> services
) {
}
