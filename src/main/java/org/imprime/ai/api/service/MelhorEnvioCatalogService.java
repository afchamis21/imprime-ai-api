package org.imprime.ai.api.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.MelhorEnvioProperties;
import org.imprime.ai.api.http.response.shipping.CarrierCatalogItem;
import org.imprime.ai.api.http.response.shipping.CarrierServiceItem;
import org.imprime.ai.api.http.response.shipping.ShippingAgencyResponse;
import org.imprime.ai.api.model.Address;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.exception.BadGatewayException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Slf4j
@Service
public class MelhorEnvioCatalogService {
    private static final String COMPANIES_CACHE_KEY = "companies";
    private static final double EARTH_RADIUS_KM = 6371.0;

    private final MelhorEnvioClient melhorEnvioClient;
    private final MelhorEnvioProperties properties;
    private final Cache<String, List<CarrierCatalogItem>> companiesCache;
    private final Cache<String, List<ShippingAgencyResponse>> agenciesByStateCache;

    public MelhorEnvioCatalogService(
            MelhorEnvioClient melhorEnvioClient,
            MelhorEnvioProperties properties
    ) {
        this.melhorEnvioClient = melhorEnvioClient;
        this.properties = properties;
        int catalogMinutes = Math.max(1, properties.getCatalogCacheTtlMinutes());
        int agenciesMinutes = Math.max(1, properties.getAgenciesCacheTtlMinutes());
        this.companiesCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofMinutes(catalogMinutes))
                .maximumSize(4)
                .build();
        this.agenciesByStateCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofMinutes(agenciesMinutes))
                .maximumSize(256)
                .build();
    }

    public boolean requiresAgency(Integer carrierCompanyId, Integer serviceId, String carrierName) {
        int compId = carrierCompanyId == null ? -1 : carrierCompanyId;
        int svcId = serviceId == null ? -1 : serviceId;
        return !ShippingQuoteService.isCorreiosCarrier(compId, svcId, carrierName);
    }

    public List<CarrierCatalogItem> listAvailableCarriers() {
        List<CarrierCatalogItem> cached = companiesCache.getIfPresent(COMPANIES_CACHE_KEY);
        if (cached != null) {
            return cached;
        }
        if (!melhorEnvioClient.isConfigured()) {
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
        JsonNode response;
        try {
            response = melhorEnvioClient.get("/api/v2/me/shipment/companies");
        } catch (RuntimeException exception) {
            log.warn("Falha ao consultar /api/v2/me/shipment/companies no Melhor Envio: {}", exception.getMessage());
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
        JsonNode rows = extractArray(response);
        if (rows == null || !rows.isArray()) {
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }

        List<CarrierCatalogItem> carriers = new ArrayList<>();
        for (JsonNode row : rows) {
            int companyId = row.path("id").asInt(-1);
            if (companyId <= 0 || isInactiveStatus(row.path("status").asText(""))) {
                continue;
            }
            String name = textOrEmpty(row.path("name"));
            if (name.isBlank()) {
                name = "Transportadora " + companyId;
            }
            String picture = textOrNull(row.path("picture"));
            List<CarrierServiceItem> services = parseServices(row.path("services"));
            if (services.isEmpty()) {
                continue;
            }
            boolean requiresAgency = requiresAgency(companyId, null, name);
            carriers.add(new CarrierCatalogItem(companyId, name, picture, requiresAgency, List.copyOf(services)));
        }
        List<CarrierCatalogItem> result = List.copyOf(carriers);
        companiesCache.put(COMPANIES_CACHE_KEY, result);
        return result;
    }

    public List<ShippingAgencyResponse> listAgenciesNear(
            int carrierCompanyId,
            Address originAddress,
            String stateOverride,
            String cityOverride,
            Integer serviceIdFilter,
            String query
    ) {
        if (carrierCompanyId <= 0) {
            return List.of();
        }
        String rawState = (stateOverride != null && !stateOverride.isBlank())
                ? stateOverride
                : (originAddress == null ? "" : originAddress.getState());
        String normalizedState = ShippingQuoteService.normalizeBrazilState(rawState);
        if (!normalizedState.matches("^[A-Z]{2}$")) {
            return List.of();
        }

        List<ShippingAgencyResponse> stateAgencies = loadAgenciesForState(carrierCompanyId, normalizedState);
        String originCityNorm = originAddress == null ? "" : normalizeSearchText(originAddress.getCity());
        String cityOverrideNorm = normalizeSearchText(cityOverride);
        String queryNorm = normalizeSearchText(query);

        Double originLat = originAddress == null ? null : validCoord(originAddress.getLatitude());
        Double originLon = originAddress == null ? null : validCoord(originAddress.getLongitude());

        List<ShippingAgencyResponse> filtered = new ArrayList<>();
        for (ShippingAgencyResponse agency : stateAgencies) {
            if (serviceIdFilter != null && agency.serviceIds() != null && !agency.serviceIds().isEmpty()
                    && !agency.serviceIds().contains(serviceIdFilter)) {
                continue;
            }
            if (!cityOverrideNorm.isBlank() && !normalizeSearchText(agency.city()).equals(cityOverrideNorm)) {
                continue;
            }
            if (!queryNorm.isBlank() && !matchesQuery(agency, queryNorm)) {
                continue;
            }
            Double distanceKm = computeDistanceKm(originLat, originLon, agency.latitude(), agency.longitude());
            filtered.add(agency.withDistanceKm(distanceKm));
        }

        Comparator<ShippingAgencyResponse> comparator = Comparator
                .<ShippingAgencyResponse, Integer>comparing(a -> a.distanceKm() != null ? 0 : 1)
                .thenComparing(a -> a.distanceKm() == null ? Double.MAX_VALUE : a.distanceKm())
                .thenComparing(a -> !originCityNorm.isBlank() && originCityNorm.equals(normalizeSearchText(a.city())) ? 0 : 1)
                .thenComparing(a -> a.name() == null ? "" : a.name(), String.CASE_INSENSITIVE_ORDER);

        filtered.sort(comparator);
        return List.copyOf(filtered);
    }

    public Optional<ShippingAgencyResponse> findAgency(
            int carrierCompanyId,
            String state,
            int agencyId,
            Address originAddress
    ) {
        if (carrierCompanyId <= 0 || agencyId <= 0) {
            return Optional.empty();
        }
        String effectiveState = (state != null && !state.isBlank())
                ? state
                : (originAddress == null ? "" : originAddress.getState());
        String normalizedState = ShippingQuoteService.normalizeBrazilState(effectiveState);
        if (!normalizedState.matches("^[A-Z]{2}$")) {
            return Optional.empty();
        }

        List<ShippingAgencyResponse> agencies = loadAgenciesForState(carrierCompanyId, normalizedState);
        Double originLat = originAddress == null ? null : validCoord(originAddress.getLatitude());
        Double originLon = originAddress == null ? null : validCoord(originAddress.getLongitude());

        for (ShippingAgencyResponse agency : agencies) {
            if (agency.id() != null && agency.id() == agencyId) {
                Double distanceKm = computeDistanceKm(originLat, originLon, agency.latitude(), agency.longitude());
                return Optional.of(agency.withDistanceKm(distanceKm));
            }
        }
        return Optional.empty();
    }

    public Optional<ShippingAgencyResponse> findNearestAgencyWithinRadius(
            int carrierCompanyId,
            Address originAddress,
            Integer serviceId
    ) {
        if (originAddress == null) {
            return Optional.empty();
        }
        List<ShippingAgencyResponse> candidates = listAgenciesNear(
                carrierCompanyId,
                originAddress,
                null,
                null,
                serviceId,
                null
        );
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        String originCityNorm = normalizeSearchText(originAddress.getCity());
        double maxKm = properties.getMaxAgencyDistanceKm();

        for (ShippingAgencyResponse agency : candidates) {
            if (agency.distanceKm() != null) {
                if (agency.distanceKm() <= maxKm) {
                    return Optional.of(agency);
                }
            } else if (!originCityNorm.isBlank() && originCityNorm.equals(normalizeSearchText(agency.city()))) {
                return Optional.of(agency);
            }
        }
        return Optional.empty();
    }

    private List<ShippingAgencyResponse> loadAgenciesForState(int carrierCompanyId, String normalizedState) {
        String cacheKey = carrierCompanyId + ":" + normalizedState;
        List<ShippingAgencyResponse> cached = agenciesByStateCache.getIfPresent(cacheKey);
        if (cached != null) {
            return cached;
        }
        if (!melhorEnvioClient.isConfigured()) {
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
        String path = "/api/v2/me/shipment/agencies?company=" + carrierCompanyId
                + "&country=BR&state=" + normalizedState;
        JsonNode response;
        try {
            response = melhorEnvioClient.get(path);
        } catch (RuntimeException exception) {
            log.warn("Falha ao consultar agências no Melhor Envio ({}): {}", path, exception.getMessage());
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
        JsonNode rows = extractArray(response);
        if (rows == null || !rows.isArray()) {
            return List.of();
        }
        List<ShippingAgencyResponse> parsed = new ArrayList<>();
        for (JsonNode row : rows) {
            int id = row.path("id").asInt(-1);
            if (id <= 0 || isInactiveStatus(row.path("status").asText(""))) {
                continue;
            }
            parsed.add(parseAgency(row, id, normalizedState));
        }
        List<ShippingAgencyResponse> result = List.copyOf(parsed);
        agenciesByStateCache.put(cacheKey, result);
        return result;
    }

    private ShippingAgencyResponse parseAgency(JsonNode row, int id, String fallbackState) {
        JsonNode addr = row.path("address");
        String street = textOrEmpty(addr.path("address"));
        String number = textOrEmpty(addr.path("number"));
        String complement = textOrEmpty(addr.path("complement"));
        String addressLine = formatAddressLine(street, number, complement);

        String district = textOrEmpty(addr.path("district"));
        JsonNode cityNode = addr.path("city");
        String city = textOrEmpty(cityNode.path("city"));
        if (city.isBlank()) {
            city = textOrEmpty(addr.path("city"));
        }
        String state = textOrEmpty(cityNode.path("state").path("state_abbr"));
        if (state.isBlank()) {
            state = fallbackState;
        } else {
            state = ShippingQuoteService.normalizeBrazilState(state);
        }
        String postalCode = ShippingQuoteService.digitsOnly(textOrEmpty(addr.path("postal_code")));
        String phone = textOrNull(row.path("phone").path("phone"));
        if (phone == null) {
            phone = textOrNull(row.path("phone"));
        }
        Double latitude = parseCoord(addr.path("latitude"));
        Double longitude = parseCoord(addr.path("longitude"));

        List<Integer> serviceIds = new ArrayList<>();
        JsonNode servicesNode = row.path("services");
        if (servicesNode.isArray()) {
            for (JsonNode svc : servicesNode) {
                int svcId = svc.isInt() ? svc.asInt(-1) : svc.path("id").asInt(-1);
                if (svcId > 0 && !serviceIds.contains(svcId)) {
                    serviceIds.add(svcId);
                }
            }
        }

        String businessHours = parseBusinessHours(row.path("business_hours"));
        return new ShippingAgencyResponse(
                id,
                textOrEmpty(row.path("name")),
                textOrNull(row.path("initials")),
                addressLine,
                district,
                city,
                state,
                postalCode,
                phone,
                latitude,
                longitude,
                null,
                List.copyOf(serviceIds),
                businessHours
        );
    }

    private List<CarrierServiceItem> parseServices(JsonNode servicesNode) {
        if (servicesNode == null || !servicesNode.isArray()) {
            return List.of();
        }
        List<CarrierServiceItem> items = new ArrayList<>();
        for (JsonNode svc : servicesNode) {
            int svcId = svc.path("id").asInt(-1);
            if (svcId <= 0 || isInactiveStatus(svc.path("status").asText(""))) {
                continue;
            }
            String name = textOrEmpty(svc.path("name"));
            if (name.isBlank()) {
                name = "Serviço " + svcId;
            }
            items.add(new CarrierServiceItem(
                    svcId,
                    name,
                    textOrNull(svc.path("type")),
                    textOrNull(svc.path("range"))
            ));
        }
        return items;
    }

    private static String formatAddressLine(String street, String number, String complement) {
        StringBuilder sb = new StringBuilder(street);
        if (!number.isBlank() && !street.endsWith(number)) {
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(number);
        }
        if (!complement.isBlank()) {
            if (!sb.isEmpty()) sb.append(" - ");
            sb.append(complement);
        }
        return sb.toString().trim();
    }

    private static String parseBusinessHours(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isString()) {
            String value = node.asText("").trim();
            return value.isBlank() ? null : value;
        }
        String text = node.toString().trim();
        return text.isBlank() || "null".equalsIgnoreCase(text) ? null : text;
    }

    private static boolean matchesQuery(ShippingAgencyResponse agency, String queryNorm) {
        return normalizeSearchText(agency.name()).contains(queryNorm)
                || normalizeSearchText(agency.initials()).contains(queryNorm)
                || normalizeSearchText(agency.addressLine()).contains(queryNorm)
                || normalizeSearchText(agency.district()).contains(queryNorm)
                || normalizeSearchText(agency.city()).contains(queryNorm)
                || normalizeSearchText(agency.postalCode()).contains(queryNorm);
    }

    static String normalizeSearchText(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return Normalizer.normalize(raw, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static Double computeDistanceKm(Double originLat, Double originLon, Double destLat, Double destLon) {
        if (originLat == null || originLon == null || destLat == null || destLon == null) {
            return null;
        }
        double km = haversineKm(originLat, originLon, destLat, destLon);
        return BigDecimal.valueOf(km).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_KM * c;
    }

    private static Double validCoord(Double val) {
        if (val == null || !Double.isFinite(val) || Math.abs(val) < 0.0001) {
            return null;
        }
        return val;
    }

    private static Double parseCoord(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return validCoord(node.asDouble());
        }
        String text = node.asText("").trim();
        if (text.isBlank()) {
            return null;
        }
        try {
            return validCoord(Double.parseDouble(text));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static JsonNode extractArray(JsonNode response) {
        if (response == null || response.isMissingNode() || response.isNull()) {
            return null;
        }
        if (response.isArray()) {
            return response;
        }
        JsonNode data = response.path("data");
        return data.isArray() ? data : null;
    }

    private static boolean isInactiveStatus(String status) {
        if (status == null || status.isBlank()) {
            return false;
        }
        String normalized = status.trim().toLowerCase(Locale.ROOT);
        return "unavailable".equals(normalized) || "inactive".equals(normalized);
    }

    private static String textOrEmpty(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return "";
        }
        return node.isString() || node.isNumber() || node.isBoolean() ? node.asText("").trim() : "";
    }

    private static String textOrNull(JsonNode node) {
        String text = textOrEmpty(node);
        return text.isBlank() ? null : text;
    }
}
