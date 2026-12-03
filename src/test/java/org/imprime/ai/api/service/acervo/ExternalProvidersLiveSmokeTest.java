package org.imprime.ai.api.service.acervo;

import org.imprime.ai.api.config.ExternalCatalogProperties;
import org.imprime.ai.api.model.enums.SafeLicense;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.EnumSet;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Smoke test contra as APIs reais (rede). Desligado por padrão:
 * {@code mvn test -Dtest=ExternalProvidersLiveSmokeTest -Dacervo.live=true}
 */
@EnabledIfSystemProperty(named = "acervo.live", matches = "true")
class ExternalProvidersLiveSmokeTest {
    private final ExternalCatalogProperties properties = new ExternalCatalogProperties();
    private final ExternalHttpClient http = new ExternalHttpClient(properties);
    private final EnumSet<SafeLicense> all = EnumSet.allOf(SafeLicense.class);

    @Test
    void sketchfabReturnsOnlySafeLicenses() {
        SketchfabProvider provider = new SketchfabProvider(http, properties);
        ExternalModelProvider.SearchPage page = provider.search(opts("vase", false));
        print("Sketchfab", page);
        assertFalse(page.items().isEmpty());
        page.items().forEach(c -> assertTrue(c.isSafe(), c.licenseRaw()));
        ExternalModelCandidate first = page.items().getFirst();
        Optional<ExternalModelCandidate> fetched = provider.fetch(first.externalId());
        assertTrue(fetched.isPresent());
        assertEquals(first.license(), fetched.get().license());
    }

    @Test
    void smithsonianGroupsPackagesWithDownloads() {
        SmithsonianProvider provider = new SmithsonianProvider(http);
        ExternalModelProvider.SearchPage page = provider.search(opts("vase", false));
        print("Smithsonian", page);
        assertFalse(page.items().isEmpty());
        ExternalModelCandidate first = page.items().getFirst();
        assertEquals(SafeLicense.CC0, first.license());
        assertNotNull(first.downloadUrl());
        assertTrue(provider.fetch(first.externalId()).isPresent());
    }

    @Test
    void nasaListsPrintableStl() {
        NasaProvider provider = new NasaProvider(http, properties);
        ExternalModelProvider.SearchPage page = provider.search(opts("apollo", true));
        print("NASA", page);
        assertFalse(page.items().isEmpty());
        ExternalModelCandidate first = page.items().getFirst();
        assertTrue(first.downloadUrl().endsWith(".stl"));
        assertTrue(provider.fetch(first.externalId()).isPresent());
    }

    @Test
    void ccByOnlyFilterExcludesPublicDomainSources() {
        assertTrue(new NasaProvider(http, properties).search(new ExternalModelProvider.SearchOptions("", EnumSet.of(SafeLicense.CC_BY), AcervoSort.RECOMMENDED, true, false, 0, 6)).items().isEmpty());
        assertTrue(new SmithsonianProvider(http).search(new ExternalModelProvider.SearchOptions("", EnumSet.of(SafeLicense.CC_BY), AcervoSort.RECOMMENDED, true, false, 0, 6)).items().isEmpty());
    }

    @Test
    void smithsonianPrintableModeKeepsOnlyStl() {
        ExternalModelProvider.SearchPage page = new SmithsonianProvider(http).search(opts("", true));
        print("Smithsonian (prontos p/ imprimir)", page);
        assertFalse(page.items().isEmpty());
        page.items().forEach(c -> assertTrue(c.printReady() && c.downloadUrl().toLowerCase().endsWith(".stl"), c.name()));
    }

    @Test
    void sketchfabIsSkippedInPrintableMode() {
        assertNotNull(new SketchfabProvider(http, properties).skipReason(opts("vase", true)));
    }

    private ExternalModelProvider.SearchOptions opts(String q, boolean printable) {
        return new ExternalModelProvider.SearchOptions(q, all, AcervoSort.RECOMMENDED, printable, false, 0, 6);
    }

    private static void print(String label, ExternalModelProvider.SearchPage page) {
        System.out.printf("%n== %s: %d itens, %d bloqueados, hasMore=%s%n", label, page.items().size(),
                page.blockedCount(), page.hasMore());
        page.items().forEach(c -> System.out.printf("  [%s] %s — %s | %s | %s | dl=%s%n",
                c.license().getCode(), c.name(), c.author(), c.formats(), c.licenseRaw(), c.downloadUrl() != null));
    }
}
