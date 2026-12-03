package org.imprime.ai.api.service;

import org.imprime.ai.api.config.MelhorEnvioProperties;
import org.imprime.ai.api.http.response.shipping.CarrierCatalogItem;
import org.imprime.ai.api.http.response.shipping.ShippingAgencyResponse;
import org.imprime.ai.api.model.Address;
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
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MelhorEnvioCatalogServiceTest {

    @Mock
    private MelhorEnvioClient melhorEnvioClient;

    private MelhorEnvioCatalogService catalogService;
    private ObjectMapper objectMapper;
    private Address origin;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().build();
        MelhorEnvioProperties properties = new MelhorEnvioProperties();
        properties.setCatalogCacheTtlMinutes(60);
        properties.setAgenciesCacheTtlMinutes(360);
        properties.setMaxAgencyDistanceKm(50.0);
        catalogService = new MelhorEnvioCatalogService(melhorEnvioClient, properties);
        lenient().when(melhorEnvioClient.isConfigured()).thenReturn(true);

        origin = new Address();
        origin.setCity("Contagem");
        origin.setState("Minas Gerais");
        origin.setZipCode("32315-100");
        origin.setLatitude(-19.9408172);
        origin.setLongitude(-44.0454269);
    }

    @Test
    void listAvailableCarriersCachesResponseAndMarksCorreiosWithoutAgencyRequirement() {
        when(melhorEnvioClient.get("/api/v2/me/shipment/companies")).thenReturn(objectMapper.readTree("""
                [
                  {
                    "id": 1,
                    "name": "Correios",
                    "status": "available",
                    "services": [
                      { "id": 1, "name": "PAC", "type": "normal", "range": "interstate", "status": "available" },
                      { "id": 2, "name": "SEDEX", "type": "express", "range": "interstate", "status": "available" }
                    ]
                  },
                  {
                    "id": 2,
                    "name": "Jadlog",
                    "status": "available",
                    "services": [
                      { "id": 3, "name": ".Package", "type": "normal", "range": "interstate", "status": "available" },
                      { "id": 4, "name": ".Com", "type": "express", "range": "interstate", "status": "available" }
                    ]
                  }
                ]
                """));

        List<CarrierCatalogItem> first = catalogService.listAvailableCarriers();
        List<CarrierCatalogItem> second = catalogService.listAvailableCarriers();

        assertEquals(2, first.size());
        assertEquals(first, second);
        assertFalse(first.get(0).requiresAgency());
        assertTrue(first.get(1).requiresAgency());
        verify(melhorEnvioClient, times(1)).get("/api/v2/me/shipment/companies");
    }

    @Test
    void listAgenciesNearFiltersInactiveSortsByHaversineDistanceAndSupportsQuery() {
        when(melhorEnvioClient.get("/api/v2/me/shipment/agencies?company=2&country=BR&state=MG"))
                .thenReturn(objectMapper.readTree("""
                        [
                          {
                            "id": 100,
                            "name": "CO INATIVA",
                            "status": "unavailable",
                            "services": [{ "id": 3 }, { "id": 4 }],
                            "address": {
                              "address": "Rua X, 1",
                              "district": "Centro",
                              "postal_code": "32315000",
                              "latitude": -19.94,
                              "longitude": -44.04,
                              "city": { "city": "Contagem", "state": { "state_abbr": "MG" } }
                            }
                          },
                          {
                            "id": 200,
                            "name": "CO UBERLANDIA",
                            "status": "available",
                            "services": [{ "id": 3 }, { "id": 4 }],
                            "address": {
                              "address": "Av Central, 500",
                              "district": "Centro",
                              "postal_code": "38400000",
                              "latitude": -18.9186,
                              "longitude": -48.2772,
                              "city": { "city": "Uberlândia", "state": { "state_abbr": "MG" } }
                            }
                          },
                          {
                            "id": 1158,
                            "name": "CO CONTAGEM 01",
                            "initials": "CO-QTG-01",
                            "status": "available",
                            "services": [{ "id": 3 }, { "id": 4 }],
                            "phone": { "phone": "3133954048" },
                            "address": {
                              "address": "Av. JOSE FARIA DA ROCHA, 3615",
                              "district": "ELDORADO",
                              "postal_code": "32315040",
                              "latitude": -19.9360294,
                              "longitude": -44.0387307,
                              "city": { "city": "Contagem", "state": { "state_abbr": "MG" } }
                            }
                          },
                          {
                            "id": 1377,
                            "name": "FL BELO HORIZONTE",
                            "status": "available",
                            "services": [{ "id": 3 }],
                            "address": {
                              "address": "Av. HELENA DE VASCONCELOS COSTA, 875",
                              "district": "CAMARGOS",
                              "postal_code": "32371685",
                              "latitude": -19.9149971,
                              "longitude": -44.053955,
                              "city": { "city": "Contagem", "state": { "state_abbr": "MG" } }
                            }
                          }
                        ]
                        """));

        List<ShippingAgencyResponse> all = catalogService.listAgenciesNear(2, origin, null, null, null, null);
        assertEquals(3, all.size());
        assertEquals(1158, all.get(0).id());
        assertNotNull(all.get(0).distanceKm());
        assertTrue(all.get(0).distanceKm() < all.get(1).distanceKm());
        assertEquals(1377, all.get(1).id());
        assertEquals(200, all.get(2).id());

        List<ShippingAgencyResponse> service4Only = catalogService.listAgenciesNear(2, origin, null, null, 4, null);
        assertEquals(List.of(1158, 200), service4Only.stream().map(ShippingAgencyResponse::id).toList());

        List<ShippingAgencyResponse> searchEldorado = catalogService.listAgenciesNear(2, origin, null, null, null, "eldorado");
        assertEquals(1, searchEldorado.size());
        assertEquals(1158, searchEldorado.get(0).id());

        // Second query reuses cached MG state list
        verify(melhorEnvioClient, times(1)).get("/api/v2/me/shipment/agencies?company=2&country=BR&state=MG");
    }

    @Test
    void findNearestAgencyWithinRadiusRejectsFarCitiesInsteadOfNationalFallback() {
        when(melhorEnvioClient.get("/api/v2/me/shipment/agencies?company=2&country=BR&state=MG"))
                .thenReturn(objectMapper.readTree("""
                        [
                          {
                            "id": 200,
                            "name": "CO UBERLANDIA",
                            "status": "available",
                            "services": [{ "id": 4 }],
                            "address": {
                              "address": "Av Central, 500",
                              "postal_code": "38400000",
                              "latitude": -18.9186,
                              "longitude": -48.2772,
                              "city": { "city": "Uberlândia", "state": { "state_abbr": "MG" } }
                            }
                          }
                        ]
                        """));

        Optional<ShippingAgencyResponse> result = catalogService.findNearestAgencyWithinRadius(2, origin, 4);
        assertTrue(result.isEmpty());
        assertTrue(MelhorEnvioCatalogService.haversineKm(-19.9408, -44.0454, -18.9186, -48.2772) > 400.0);
    }
}
