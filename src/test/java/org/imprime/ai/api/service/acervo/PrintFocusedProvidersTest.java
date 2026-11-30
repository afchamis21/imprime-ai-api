package org.imprime.ai.api.service.acervo;

import org.imprime.ai.api.model.enums.SafeLicense;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PrintFocusedProvidersTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void myMiniFactoryAcceptsOnlyCommercialRemixAndShare() {
        assertEquals(SafeLicense.CC_BY, MyMiniFactoryProvider.classifyFlags(Map.of(
                "commercial-use", true, "remix", true, "share", true, "mention", true)));
        assertEquals(SafeLicense.CC_BY, MyMiniFactoryProvider.classifyFlags(Map.of(
                "commercial-use", true, "remix", true, "share", true, "mention", false)));
    }

    @Test
    void myMiniFactoryBlocksNonCommercialNoRemixNoShareOrStore() {
        assertNull(MyMiniFactoryProvider.classifyFlags(Map.of("commercial-use", false, "remix", true, "share", true)));
        assertNull(MyMiniFactoryProvider.classifyFlags(Map.of("commercial-use", true, "remix", false, "share", true)));
        assertNull(MyMiniFactoryProvider.classifyFlags(Map.of("commercial-use", true, "remix", true, "share", false)));
        assertNull(MyMiniFactoryProvider.classifyFlags(Map.of(
                "commercial-use", true, "remix", true, "share", true, "store", true)));
        assertNull(MyMiniFactoryProvider.classifyFlags(Map.of()));
    }

    @Test
    void thingiverseMainFilePrefers3mfThenLargestStl() throws Exception {
        JsonNode withThreeMf = mapper.readTree("""
                [{"id":1,"name":"base.stl","size":900},
                 {"id":2,"name":"plate.3mf","size":100},
                 {"id":3,"name":"readme.pdf","size":5000}]""");
        assertEquals("plate.3mf", ThingiverseProvider.mainPrintableFile(withThreeMf).path("name").asString());

        JsonNode onlyStl = mapper.readTree("""
                [{"id":1,"name":"small.stl","size":10},
                 {"id":2,"name":"big.STL","size":999},
                 {"id":3,"name":"photo.jpg","size":5000}]""");
        assertEquals("big.STL", ThingiverseProvider.mainPrintableFile(onlyStl).path("name").asString());

        JsonNode none = mapper.readTree("""
                [{"id":1,"name":"model.step","size":10}]""");
        assertNull(ThingiverseProvider.mainPrintableFile(none));
    }
}
