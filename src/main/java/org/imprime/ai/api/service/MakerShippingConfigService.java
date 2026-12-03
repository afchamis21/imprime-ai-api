package org.imprime.ai.api.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.MelhorEnvioProperties;
import org.imprime.ai.api.http.request.maker.UpdateMakerShippingSettingsRequest;
import org.imprime.ai.api.http.request.maker.UpdateMakerShippingSettingsRequest.CarrierSettingInput;
import org.imprime.ai.api.http.response.maker.MakerShippingSettingsResponse;
import org.imprime.ai.api.http.response.maker.MakerShippingSettingsResponse.CarrierServiceOption;
import org.imprime.ai.api.http.response.maker.MakerShippingSettingsResponse.MakerCarrierConfigResponse;
import org.imprime.ai.api.http.response.maker.MakerShippingSettingsResponse.OriginAddressSummary;
import org.imprime.ai.api.http.response.shipping.CarrierCatalogItem;
import org.imprime.ai.api.http.response.shipping.CarrierServiceItem;
import org.imprime.ai.api.http.response.shipping.ShippingAgencyResponse;
import org.imprime.ai.api.model.Address;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.MakerShippingCarrierConfig;
import org.imprime.ai.api.model.enums.EntityType;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.repo.db.AddressRepository;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.MakerShippingCarrierConfigRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class MakerShippingConfigService {
    public static final int CORREIOS_COMPANY_ID = 1;
    public static final List<Integer> DEFAULT_CORREIOS_SERVICE_IDS = List.of(1, 2, 17);

    private static final List<CarrierCatalogItem> OFFLINE_FALLBACK_CATALOG = List.of(
            new CarrierCatalogItem(
                    CORREIOS_COMPANY_ID,
                    "Correios",
                    null,
                    false,
                    List.of(
                            new CarrierServiceItem(1, "PAC", "normal", "interstate"),
                            new CarrierServiceItem(2, "SEDEX", "express", "interstate"),
                            new CarrierServiceItem(17, "Mini Envios", "economic", "interstate")
                    )
            )
    );

    private final MakerCompanyResolver makerCompanyResolver;
    private final MakerShippingCarrierConfigRepository configRepository;
    private final AddressRepository addressRepository;
    private final CompanyRepository companyRepository;
    private final MelhorEnvioClient melhorEnvioClient;
    private final MelhorEnvioCatalogService melhorEnvioCatalogService;
    private final MelhorEnvioProperties properties;
    private final ObjectMapper objectMapper;

    public MakerShippingSettingsResponse getSettings() {
        Company company = makerCompanyResolver.requireActiveMakerCompany();
        return buildSettingsForCompany(company);
    }

    public MakerShippingSettingsResponse buildSettingsForCompany(Company company) {
        Address origin = resolveCompanyOriginAddress(company);
        OriginAddressSummary originSummary = toOriginSummary(origin);

        boolean configured = melhorEnvioClient.isConfigured();
        List<CarrierCatalogItem> catalog = configured
                ? melhorEnvioCatalogService.listAvailableCarriers()
                : OFFLINE_FALLBACK_CATALOG;

        List<MakerShippingCarrierConfig> savedConfigs = configRepository
                .findAllByCompanyIdAndStatusOrderByCarrierCompanyIdAsc(company.getId(), StatusCd.ACTIVE);
        boolean usingDefault = savedConfigs.isEmpty();

        Map<Integer, MakerShippingCarrierConfig> byCarrierId = new LinkedHashMap<>();
        for (MakerShippingCarrierConfig cfg : savedConfigs) {
            byCarrierId.put(cfg.getCarrierCompanyId(), cfg);
        }

        List<MakerCarrierConfigResponse> carriers = new ArrayList<>();
        for (CarrierCatalogItem catalogItem : catalog) {
            MakerShippingCarrierConfig saved = byCarrierId.remove(catalogItem.companyId());
            carriers.add(mergeCarrierConfig(catalogItem, saved, origin, usingDefault));
        }

        // Preserve any saved carrier config even if temporarily omitted from live catalog.
        for (MakerShippingCarrierConfig remaining : byCarrierId.values()) {
            boolean requiresAgency = melhorEnvioCatalogService.requiresAgency(
                    remaining.getCarrierCompanyId(), null, remaining.getCarrierName());
            List<Integer> enabledIds = parseIntegerList(remaining.getEnabledServiceIdsJson());
            List<CarrierServiceItem> fallbackServices = enabledIds.stream()
                    .map(id -> new CarrierServiceItem(id, "Serviço " + id, null, null))
                    .toList();
            CarrierCatalogItem syntheticCatalog = new CarrierCatalogItem(
                    remaining.getCarrierCompanyId(),
                    remaining.getCarrierName(),
                    null,
                    requiresAgency,
                    fallbackServices
            );
            carriers.add(mergeCarrierConfig(syntheticCatalog, remaining, origin, usingDefault));
        }

        return new MakerShippingSettingsResponse(
                originSummary,
                usingDefault,
                properties.getMaxAgencyDistanceKm(),
                configured,
                List.copyOf(carriers)
        );
    }

    public List<ShippingAgencyResponse> searchAgencies(
            Integer carrierCompanyId,
            String state,
            String city,
            Integer serviceId,
            String query
    ) {
        if (carrierCompanyId == null || carrierCompanyId <= 0) {
            throw new BadRequestException(MessageCd.SHIPPING_CARRIER_NOT_FOUND);
        }
        Company company = makerCompanyResolver.requireActiveMakerCompany();
        Address origin = resolveCompanyOriginAddress(company);
        return melhorEnvioCatalogService.listAgenciesNear(
                carrierCompanyId,
                origin,
                state,
                city,
                serviceId,
                query
        );
    }

    @Transactional
    public MakerShippingSettingsResponse updateSettings(UpdateMakerShippingSettingsRequest request) {
        Company company = makerCompanyResolver.requireActiveMakerCompany();
        Address origin = resolveCompanyOriginAddress(company);

        List<CarrierCatalogItem> catalog = melhorEnvioCatalogService.listAvailableCarriers();
        Map<Integer, CarrierCatalogItem> catalogById = catalog.stream()
                .collect(Collectors.toMap(CarrierCatalogItem::companyId, c -> c, (a, b) -> a, LinkedHashMap::new));

        for (CarrierSettingInput input : request.carriers()) {
            CarrierCatalogItem catalogItem = catalogById.get(input.carrierCompanyId());
            if (catalogItem == null) {
                throw new BadRequestException(MessageCd.SHIPPING_CARRIER_NOT_FOUND);
            }
            Set<Integer> validServiceIds = catalogItem.services().stream()
                    .map(CarrierServiceItem::id)
                    .collect(Collectors.toCollection(LinkedHashSet::new));

            List<Integer> selectedServices = normalizeSelectedServiceIds(input.enabledServiceIds(), validServiceIds);
            if (input.enabled() && selectedServices.isEmpty()) {
                throw new BadRequestException(MessageCd.SHIPPING_SERVICE_REQUIRED);
            }

            MakerShippingCarrierConfig entity = configRepository
                    .findByCompanyIdAndCarrierCompanyIdAndStatus(
                            company.getId(), catalogItem.companyId(), StatusCd.ACTIVE)
                    .orElseGet(MakerShippingCarrierConfig::new);
            entity.setCompanyId(company.getId());
            entity.setCarrierCompanyId(catalogItem.companyId());
            entity.setCarrierName(catalogItem.name());
            entity.setEnabled(input.enabled());
            entity.setEnabledServiceIdsJson(writeJson(selectedServices, "[]"));

            if (catalogItem.requiresAgency()) {
                if (input.enabled()) {
                    if (input.agencyId() == null || input.agencyId() <= 0) {
                        throw new BadRequestException(MessageCd.SHIPPING_AGENCY_REQUIRED);
                    }
                    ShippingAgencyResponse agency = resolveAndValidateAgency(
                            catalogItem.companyId(),
                            input.agencyState(),
                            input.agencyId(),
                            selectedServices,
                            origin
                    );
                    entity.setAgencyId(agency.id());
                    entity.setAgencySnapshotJson(writeJson(agency, null));
                } else if (input.agencyId() != null && input.agencyId() > 0) {
                    ShippingAgencyResponse agency = resolveAndValidateAgency(
                            catalogItem.companyId(),
                            input.agencyState(),
                            input.agencyId(),
                            selectedServices,
                            origin
                    );
                    entity.setAgencyId(agency.id());
                    entity.setAgencySnapshotJson(writeJson(agency, null));
                }
            } else {
                entity.setAgencyId(null);
                entity.setAgencySnapshotJson(null);
            }

            configRepository.save(entity);
        }

        return buildSettingsForCompany(company);
    }

    public List<Integer> resolveAllowedServiceIds(Company company) {
        if (company == null || company.getId() == null) {
            return DEFAULT_CORREIOS_SERVICE_IDS;
        }
        List<MakerShippingCarrierConfig> savedConfigs = configRepository
                .findAllByCompanyIdAndStatusOrderByCarrierCompanyIdAsc(company.getId(), StatusCd.ACTIVE);
        if (savedConfigs.isEmpty()) {
            return DEFAULT_CORREIOS_SERVICE_IDS;
        }

        Set<Integer> allowed = new LinkedHashSet<>();
        for (MakerShippingCarrierConfig cfg : savedConfigs) {
            if (!Boolean.TRUE.equals(cfg.getEnabled())) {
                continue;
            }
            boolean requiresAgency = melhorEnvioCatalogService.requiresAgency(
                    cfg.getCarrierCompanyId(), null, cfg.getCarrierName());
            if (requiresAgency && (cfg.getAgencyId() == null || cfg.getAgencyId() <= 0)) {
                continue;
            }
            for (Integer serviceId : parseIntegerList(cfg.getEnabledServiceIdsJson())) {
                if (serviceId != null && serviceId > 0) {
                    allowed.add(serviceId);
                }
            }
        }
        return allowed.stream().sorted().toList();
    }

    public Optional<ConfiguredAgency> findConfiguredAgency(Long companyId, Integer carrierCompanyId, Integer serviceId) {
        if (companyId == null || carrierCompanyId == null || carrierCompanyId <= 0) {
            return Optional.empty();
        }
        Optional<MakerShippingCarrierConfig> configOpt = configRepository
                .findByCompanyIdAndCarrierCompanyIdAndStatus(companyId, carrierCompanyId, StatusCd.ACTIVE);
        if (configOpt.isEmpty()) {
            return Optional.empty();
        }
        MakerShippingCarrierConfig config = configOpt.get();
        if (!Boolean.TRUE.equals(config.getEnabled()) || config.getAgencyId() == null || config.getAgencyId() <= 0) {
            return Optional.empty();
        }
        ShippingAgencyResponse agency = parseAgencySnapshot(config.getAgencySnapshotJson());
        if (serviceId != null && agency != null && agency.serviceIds() != null && !agency.serviceIds().isEmpty()
                && !agency.serviceIds().contains(serviceId)) {
            return Optional.empty();
        }
        return Optional.of(new ConfiguredAgency(config.getAgencyId(), agency));
    }

    public Address resolveCompanyOriginAddress(Long companyId) {
        if (companyId == null) {
            return null;
        }
        return companyRepository.findById(companyId)
                .map(this::resolveCompanyOriginAddress)
                .orElseGet(() -> addressRepository
                        .findAllByOwnerTypeAndOwnerIdAndStatus(EntityType.COMPANY, companyId, StatusCd.ACTIVE)
                        .stream().findFirst().orElse(null));
    }

    public Address resolveCompanyOriginAddress(Company company) {
        if (company == null || company.getId() == null) {
            return null;
        }
        if (company.getAddressId() != null) {
            Address address = addressRepository.findById(company.getAddressId()).orElse(null);
            if (address != null && address.getStatus() == StatusCd.ACTIVE
                    && address.getOwnerType() == EntityType.COMPANY
                    && company.getId().equals(address.getOwnerId())) {
                return address;
            }
        }
        return addressRepository.findAllByOwnerTypeAndOwnerIdAndStatus(EntityType.COMPANY, company.getId(), StatusCd.ACTIVE)
                .stream().findFirst().orElse(null);
    }

    public ShippingAgencyResponse parseAgencySnapshot(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, ShippingAgencyResponse.class);
        } catch (Exception exception) {
            log.debug("Não foi possível ler agency_snapshot JSON: {}", exception.getMessage());
            return null;
        }
    }

    private MakerCarrierConfigResponse mergeCarrierConfig(
            CarrierCatalogItem catalogItem,
            MakerShippingCarrierConfig saved,
            Address origin,
            boolean usingDefault
    ) {
        List<CarrierServiceOption> availableServices = catalogItem.services().stream()
                .map(svc -> new CarrierServiceOption(svc.id(), svc.name(), svc.type()))
                .toList();

        boolean enabled;
        List<Integer> enabledServiceIds;
        ShippingAgencyResponse selectedAgency = null;

        if (saved == null) {
            boolean defaultCorreios = usingDefault && catalogItem.companyId() == CORREIOS_COMPANY_ID;
            enabled = defaultCorreios;
            enabledServiceIds = defaultCorreios
                    ? catalogItem.services().stream().map(CarrierServiceItem::id).toList()
                    : List.of();
        } else {
            enabled = Boolean.TRUE.equals(saved.getEnabled());
            Set<Integer> availableIds = catalogItem.services().stream()
                    .map(CarrierServiceItem::id)
                    .collect(Collectors.toSet());
            enabledServiceIds = parseIntegerList(saved.getEnabledServiceIdsJson()).stream()
                    .filter(availableIds::contains)
                    .toList();
            selectedAgency = parseAgencySnapshot(saved.getAgencySnapshotJson());
            if (selectedAgency == null && saved.getAgencyId() != null && saved.getAgencyId() > 0) {
                selectedAgency = new ShippingAgencyResponse(
                        saved.getAgencyId(),
                        "Ponto #" + saved.getAgencyId(),
                        null, "", "", "", "", "", null, null, null, null, List.of(), null
                );
            }
        }

        if (selectedAgency != null) {
            selectedAgency = recalculateDistance(selectedAgency, origin);
        }

        OutOfRegionCheck regionCheck = evaluateOutOfRegion(catalogItem.requiresAgency(), enabled, selectedAgency, origin);
        return new MakerCarrierConfigResponse(
                catalogItem.companyId(),
                catalogItem.name(),
                catalogItem.picture(),
                catalogItem.requiresAgency(),
                enabled,
                enabledServiceIds,
                availableServices,
                selectedAgency,
                regionCheck.outOfRegion(),
                regionCheck.reason()
        );
    }

    private ShippingAgencyResponse resolveAndValidateAgency(
            int carrierCompanyId,
            String agencyState,
            int agencyId,
            List<Integer> selectedServices,
            Address origin
    ) {
        ShippingAgencyResponse agency = melhorEnvioCatalogService
                .findAgency(carrierCompanyId, agencyState, agencyId, origin)
                .orElseThrow(() -> new BadRequestException(MessageCd.SHIPPING_AGENCY_UNAVAILABLE));

        if (agency.serviceIds() != null && !agency.serviceIds().isEmpty() && !selectedServices.isEmpty()) {
            boolean allSupported = agency.serviceIds().containsAll(selectedServices);
            if (!allSupported) {
                throw new BadRequestException(MessageCd.SHIPPING_AGENCY_INCOMPATIBLE);
            }
        }
        return agency;
    }

    private List<Integer> normalizeSelectedServiceIds(List<Integer> rawIds, Set<Integer> validServiceIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            return List.of();
        }
        Set<Integer> normalized = new LinkedHashSet<>();
        for (Integer id : rawIds) {
            if (id == null) continue;
            if (!validServiceIds.contains(id)) {
                throw new BadRequestException(MessageCd.SHIPPING_CARRIER_NOT_FOUND);
            }
            normalized.add(id);
        }
        return List.copyOf(normalized);
    }

    private ShippingAgencyResponse recalculateDistance(ShippingAgencyResponse agency, Address origin) {
        if (origin == null || origin.getLatitude() == null || origin.getLongitude() == null
                || agency.latitude() == null || agency.longitude() == null) {
            return agency;
        }
        if (Math.abs(origin.getLatitude()) < 0.0001 || Math.abs(origin.getLongitude()) < 0.0001
                || Math.abs(agency.latitude()) < 0.0001 || Math.abs(agency.longitude()) < 0.0001) {
            return agency;
        }
        double km = MelhorEnvioCatalogService.haversineKm(
                origin.getLatitude(), origin.getLongitude(),
                agency.latitude(), agency.longitude()
        );
        double rounded = BigDecimal.valueOf(km).setScale(1, RoundingMode.HALF_UP).doubleValue();
        return agency.withDistanceKm(rounded);
    }

    private OutOfRegionCheck evaluateOutOfRegion(
            boolean requiresAgency,
            boolean enabled,
            ShippingAgencyResponse agency,
            Address origin
    ) {
        if (!requiresAgency || !enabled || agency == null || origin == null) {
            return new OutOfRegionCheck(false, null);
        }
        String originState = ShippingQuoteService.normalizeBrazilState(origin.getState());
        String agencyState = ShippingQuoteService.normalizeBrazilState(agency.state());
        if (!originState.isBlank() && !agencyState.isBlank() && !originState.equals(agencyState)) {
            return new OutOfRegionCheck(true,
                    "O ponto selecionado fica em " + agencyState + ", diferente da UF atual do estúdio (" + originState + ").");
        }
        if (agency.distanceKm() != null && agency.distanceKm() > properties.getMaxAgencyDistanceKm()) {
            String formatted = String.format(Locale.forLanguageTag("pt-BR"),
                    "O ponto selecionado está a %.1f km do estúdio (acima do limite recomendado de %.0f km).",
                    agency.distanceKm(), properties.getMaxAgencyDistanceKm());
            return new OutOfRegionCheck(true, formatted);
        }
        return new OutOfRegionCheck(false, null);
    }

    private OriginAddressSummary toOriginSummary(Address origin) {
        if (origin == null) {
            return new OriginAddressSummary(null, null, null, null, null, null, null, null, false);
        }
        String zipDigits = ShippingQuoteService.digitsOnly(origin.getZipCode());
        String normalizedState = ShippingQuoteService.normalizeBrazilState(origin.getState());
        boolean complete = zipDigits.length() == 8
                && !ShippingQuoteService.trimToEmpty(origin.getCity()).isBlank()
                && normalizedState.matches("^[A-Z]{2}$")
                && !ShippingQuoteService.trimToEmpty(origin.getAddressLine1()).isBlank();
        return new OriginAddressSummary(
                origin.getGuid(),
                origin.getAddressLine1(),
                origin.getNeighborhood(),
                origin.getCity(),
                normalizedState.isBlank() ? origin.getState() : normalizedState,
                origin.getZipCode(),
                origin.getLatitude(),
                origin.getLongitude(),
                complete
        );
    }

    private List<Integer> parseIntegerList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception exception) {
            return List.of();
        }
    }

    private String writeJson(Object value, String fallback) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception exception) {
            return fallback;
        }
    }

    public record ConfiguredAgency(Integer agencyId, ShippingAgencyResponse agency) {
    }

    private record OutOfRegionCheck(boolean outOfRegion, String reason) {
    }
}
