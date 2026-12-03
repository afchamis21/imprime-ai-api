package org.imprime.ai.api.service;

import org.imprime.ai.api.config.MelhorEnvioProperties;
import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.request.maker.UpdateMakerShippingSettingsRequest;
import org.imprime.ai.api.http.request.maker.UpdateMakerShippingSettingsRequest.CarrierSettingInput;
import org.imprime.ai.api.http.response.maker.MakerShippingSettingsResponse;
import org.imprime.ai.api.http.response.shipping.ShippingAgencyResponse;
import org.imprime.ai.api.model.Address;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.MakerShippingCarrierConfig;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.EntityType;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.repo.db.AddressRepository;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.MakerShippingCarrierConfigRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MakerShippingConfigServiceTest {

    @Mock
    private MakerCompanyResolver makerCompanyResolver;
    @Mock
    private MakerShippingCarrierConfigRepository configRepository;
    @Mock
    private AddressRepository addressRepository;
    @Mock
    private CompanyRepository companyRepository;
    @Mock
    private MelhorEnvioClient melhorEnvioClient;

    private MelhorEnvioCatalogService catalogService;
    private MakerShippingConfigService shippingConfigService;
    private ObjectMapper objectMapper;

    private Company company;
    private Address origin;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().build();
        MelhorEnvioProperties properties = new MelhorEnvioProperties();
        properties.setMaxAgencyDistanceKm(50.0);
        catalogService = new MelhorEnvioCatalogService(melhorEnvioClient, properties);
        shippingConfigService = new MakerShippingConfigService(
                makerCompanyResolver,
                configRepository,
                addressRepository,
                companyRepository,
                melhorEnvioClient,
                catalogService,
                properties,
                objectMapper
        );

        User makerUser = new User();
        makerUser.setId(7L);
        makerUser.setGuid("maker-7");
        makerUser.setCompanyId(4L);
        ServiceContext.getContext().setUser(makerUser);

        company = new Company();
        company.setId(4L);
        company.setGuid("company-4");
        company.setName("Amorim 3D");
        company.setAddressId(10L);
        company.setStatus(StatusCd.ACTIVE);

        origin = new Address();
        origin.setId(10L);
        origin.setGuid("addr-10");
        origin.setOwnerType(EntityType.COMPANY);
        origin.setOwnerId(4L);
        origin.setStatus(StatusCd.ACTIVE);
        origin.setAddressLine1("Rua Norberto Mayer, 304");
        origin.setNeighborhood("Eldorado");
        origin.setCity("Contagem");
        origin.setState("MG");
        origin.setZipCode("32315-100");
        origin.setLatitude(-19.9408172);
        origin.setLongitude(-44.0454269);

        lenient().when(makerCompanyResolver.requireActiveMakerCompany()).thenReturn(company);
        lenient().when(addressRepository.findById(10L)).thenReturn(Optional.of(origin));
        lenient().when(melhorEnvioClient.isConfigured()).thenReturn(true);
        lenient().when(melhorEnvioClient.get("/api/v2/me/shipment/companies")).thenReturn(objectMapper.readTree("""
                [
                  {
                    "id": 1,
                    "name": "Correios",
                    "status": "available",
                    "services": [
                      { "id": 1, "name": "PAC", "type": "normal" },
                      { "id": 2, "name": "SEDEX", "type": "express" },
                      { "id": 17, "name": "Mini Envios", "type": "economic" }
                    ]
                  },
                  {
                    "id": 2,
                    "name": "Jadlog",
                    "status": "available",
                    "services": [
                      { "id": 3, "name": ".Package", "type": "normal" },
                      { "id": 4, "name": ".Com", "type": "express" }
                    ]
                  }
                ]
                """));
    }

    @AfterEach
    void tearDown() {
        ServiceContext.clear();
    }

    @Test
    void defaultsToCorreiosOnlyWhenMakerHasNoSavedConfig() {
        when(configRepository.findAllByCompanyIdAndStatusOrderByCarrierCompanyIdAsc(4L, StatusCd.ACTIVE))
                .thenReturn(List.of());

        List<Integer> allowed = shippingConfigService.resolveAllowedServiceIds(company);
        assertEquals(MakerShippingConfigService.DEFAULT_CORREIOS_SERVICE_IDS, allowed);

        MakerShippingSettingsResponse settings = shippingConfigService.getSettings();
        assertTrue(settings.usingDefaultConfig());
        assertEquals(2, settings.carriers().size());
        assertTrue(settings.carriers().get(0).enabled());
        assertEquals(List.of(1, 2, 17), settings.carriers().get(0).enabledServiceIds());
        assertFalse(settings.carriers().get(1).enabled());
    }

    @Test
    void updateSettingsValidatesAgencyRequirementCompatibilityAndPersistsSnapshot() {
        when(melhorEnvioClient.get("/api/v2/me/shipment/agencies?company=2&country=BR&state=MG"))
                .thenReturn(objectMapper.readTree("""
                        [
                          {
                            "id": 1158,
                            "name": "CO CONTAGEM 01",
                            "initials": "CO-QTG-01",
                            "status": "available",
                            "services": [{ "id": 3 }],
                            "phone": { "phone": "3133954048" },
                            "address": {
                              "address": "Av. JOSE FARIA DA ROCHA, 3615",
                              "district": "ELDORADO",
                              "postal_code": "32315040",
                              "latitude": -19.9360294,
                              "longitude": -44.0387307,
                              "city": { "city": "Contagem", "state": { "state_abbr": "MG" } }
                            }
                          }
                        ]
                        """));

        // 1) Jadlog habilitada sem agência -> SHP_001
        BadRequestException missingAgency = assertThrows(BadRequestException.class, () ->
                shippingConfigService.updateSettings(new UpdateMakerShippingSettingsRequest(List.of(
                        new CarrierSettingInput(2, true, List.of(3), null, "MG")
                ))));
        assertEquals(MessageCd.SHIPPING_AGENCY_REQUIRED, missingAgency.getMessageCd());

        // 2) Transportadora habilitada sem serviços -> SHP_005
        BadRequestException missingServices = assertThrows(BadRequestException.class, () ->
                shippingConfigService.updateSettings(new UpdateMakerShippingSettingsRequest(List.of(
                        new CarrierSettingInput(1, true, List.of(), null, null)
                ))));
        assertEquals(MessageCd.SHIPPING_SERVICE_REQUIRED, missingServices.getMessageCd());

        // 3) Agência só suporta serviço 3, mas pediu serviço 4 -> SHP_002
        BadRequestException incompatible = assertThrows(BadRequestException.class, () ->
                shippingConfigService.updateSettings(new UpdateMakerShippingSettingsRequest(List.of(
                        new CarrierSettingInput(2, true, List.of(3, 4), 1158, "MG")
                ))));
        assertEquals(MessageCd.SHIPPING_AGENCY_INCOMPATIBLE, incompatible.getMessageCd());

        // 4) Salva Correios + Jadlog com serviço 3 e ponto 1158
        when(configRepository.findByCompanyIdAndCarrierCompanyIdAndStatus(4L, 1, StatusCd.ACTIVE))
                .thenReturn(Optional.empty());
        when(configRepository.findByCompanyIdAndCarrierCompanyIdAndStatus(4L, 2, StatusCd.ACTIVE))
                .thenReturn(Optional.empty());
        when(configRepository.save(any(MakerShippingCarrierConfig.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        shippingConfigService.updateSettings(new UpdateMakerShippingSettingsRequest(List.of(
                new CarrierSettingInput(1, true, List.of(2), null, null),
                new CarrierSettingInput(2, true, List.of(3), 1158, "MG")
        )));

        verify(configRepository, times(2)).save(any(MakerShippingCarrierConfig.class));
    }

    @Test
    void detectsOutOfRegionWhenOriginMovesToDifferentState() {
        origin.setState("SP");
        origin.setLatitude(-23.5614);
        origin.setLongitude(-46.6559);

        ShippingAgencyResponse savedAgency = new ShippingAgencyResponse(
                1158, "CO CONTAGEM 01", "CO-QTG-01", "Av. JOSE FARIA DA ROCHA, 3615",
                "ELDORADO", "Contagem", "MG", "32315040", "3133954048",
                -19.9360294, -44.0387307, 0.9, List.of(3, 4), null);
        MakerShippingCarrierConfig jadlogCfg = new MakerShippingCarrierConfig();
        jadlogCfg.setCompanyId(4L);
        jadlogCfg.setCarrierCompanyId(2);
        jadlogCfg.setCarrierName("Jadlog");
        jadlogCfg.setEnabled(true);
        jadlogCfg.setEnabledServiceIdsJson("[3]");
        jadlogCfg.setAgencyId(1158);
        jadlogCfg.setAgencySnapshotJson(objectMapper.writeValueAsString(savedAgency));

        when(configRepository.findAllByCompanyIdAndStatusOrderByCarrierCompanyIdAsc(4L, StatusCd.ACTIVE))
                .thenReturn(List.of(jadlogCfg));

        MakerShippingSettingsResponse response = shippingConfigService.getSettings();
        MakerShippingSettingsResponse.MakerCarrierConfigResponse jadlogResp = response.carriers().stream()
                .filter(c -> c.carrierCompanyId() == 2)
                .findFirst()
                .orElseThrow();

        assertFalse(response.usingDefaultConfig());
        assertTrue(jadlogResp.agencyOutOfRegion());
        assertNotNull(jadlogResp.outOfRegionReason());
        assertTrue(jadlogResp.outOfRegionReason().contains("MG"));
    }
}
