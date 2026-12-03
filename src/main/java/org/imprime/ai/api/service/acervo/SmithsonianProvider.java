package org.imprime.ai.api.service.acervo;

import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.FileFormat3D;
import org.imprime.ai.api.model.enums.SafeLicense;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Smithsonian 3D API (Open Access). Todo o acervo 3D publicado é CC0. A API devolve arquivos
 * individuais, que agrupamos por pacote 3D ({@code model_url}).
 */
@Component
@RequiredArgsConstructor
public class SmithsonianProvider implements ExternalModelProvider {
    private static final String SEARCH_URL = "https://3d-api.si.edu/api/v1.0/content/file/search";
    private static final String VOYAGER_URL = "https://3d-api.si.edu/voyager/";
    private static final String LICENSE_RAW = "CC0 — Smithsonian Open Access";
    private static final int MAX_ROWS = 1000;

    private final ExternalHttpClient http;

    @Override
    public ExternalCatalogSource source() {
        return ExternalCatalogSource.SMITHSONIAN;
    }

    @Override
    public boolean isConfigured() {
        return true;
    }

    @Override
    public SearchPage search(SearchOptions options) {
        if (!options.licenses().contains(SafeLicense.CC0) || options.featuredOnly()) {
            return SearchPage.empty();
        }
        int page = options.page();
        int pageSize = options.pageSize();
        List<ExternalModelCandidate> all = options.printableOnly()
                // Escaneamentos de museu raramente são imprimíveis; no modo de impressão só entram pacotes com STL fechado.
                ? printableCatalog(options.query())
                : searchAll(options.query());
        int from = Math.min(all.size(), page * pageSize);
        int to = Math.min(all.size(), from + pageSize);
        return new SearchPage(all.subList(from, to), 0, to < all.size(), (long) all.size());
    }

    @Override
    public Optional<ExternalModelCandidate> fetch(String externalId) {
        if (externalId == null || !externalId.matches("[a-fA-F0-9-]{20,64}")) {
            return Optional.empty();
        }
        return groupRows(loadRows(externalId)).stream()
                .filter(c -> c.externalId().equalsIgnoreCase(externalId))
                .findFirst();
    }

    private List<ExternalModelCandidate> searchAll(String query) {
        String term = query == null ? "" : query.trim();
        return http.cached("smithsonian:" + term.toLowerCase(Locale.ROOT), http.defaultTtl(),
                () -> groupRows(loadRows(term)));
    }

    /**
     * Pacotes com STL publicado (geralmente "Water_tight"). A API filtra por {@code file_type=stl}; depois
     * buscamos as demais linhas de cada pacote para obter imagens e formatos alternativos.
     */
    private List<ExternalModelCandidate> printableCatalog(String query) {
        String term = query == null ? "" : query.trim();
        return http.cached("smithsonian:stl:" + term.toLowerCase(Locale.ROOT), Duration.ofHours(6), () -> {
            URI uri = UriComponentsBuilder.fromUriString(SEARCH_URL)
                    .queryParam("rows", MAX_ROWS)
                    .queryParam("file_type", "stl")
                    .queryParamIfPresent("q", Optional.of(term).filter(t -> !t.isBlank()))
                    .encode().build().toUri();
            Set<String> packages = new LinkedHashSet<>();
            for (JsonNode row : http.getJsonCached(uri, Map.of()).path("rows")) {
                String modelUrl = JsonText.text(row.path("content"), "model_url");
                if (modelUrl != null && modelUrl.startsWith("3d_package:")) packages.add(modelUrl.substring("3d_package:".length()));
            }
            List<ExternalModelCandidate> result = new ArrayList<>();
            for (String uuid : packages) {
                fetch(uuid).filter(ExternalModelCandidate::printReady).ifPresent(result::add);
            }
            return result;
        });
    }

    private JsonNode loadRows(String term) {
        URI uri = UriComponentsBuilder.fromUriString(SEARCH_URL)
                .queryParam("rows", MAX_ROWS)
                .queryParamIfPresent("q", Optional.ofNullable(term).filter(t -> !t.isBlank()))
                .encode()
                .build()
                .toUri();
        return http.getJsonCached(uri, Map.of());
    }

    private List<ExternalModelCandidate> groupRows(JsonNode body) {
        Map<String, List<JsonNode>> byPackage = new LinkedHashMap<>();
        Map<String, String> titles = new LinkedHashMap<>();
        if (body == null) return List.of();
        for (JsonNode row : body.path("rows")) {
            JsonNode content = row.path("content");
            String modelUrl = JsonText.text(content, "model_url");
            if (modelUrl == null || !modelUrl.startsWith("3d_package:")) continue;
            byPackage.computeIfAbsent(modelUrl, k -> new ArrayList<>()).add(content);
            titles.putIfAbsent(modelUrl, JsonText.text(row, "title"));
        }

        List<ExternalModelCandidate> result = new ArrayList<>();
        byPackage.forEach((modelUrl, files) -> {
            ExternalModelCandidate candidate = toCandidate(modelUrl, titles.get(modelUrl), files);
            if (candidate != null) result.add(candidate);
        });
        return result;
    }

    private ExternalModelCandidate toCandidate(String modelUrl, String title, List<JsonNode> files) {
        Map<String, String> imagesByQuality = new LinkedHashMap<>();
        String stl = null, objZip = null, glb = null;
        Long stlSize = null, objSize = null, glbSize = null;
        Set<FileFormat3D> formats = new LinkedHashSet<>();

        for (JsonNode file : files) {
            String usage = JsonText.text(file, "usage");
            String type = Optional.ofNullable(JsonText.text(file, "file_type")).orElse("").toLowerCase(Locale.ROOT);
            String uri = JsonText.text(file, "uri");
            String quality = Optional.ofNullable(JsonText.text(file, "quality")).orElse("").toLowerCase(Locale.ROOT);
            if (uri == null) continue;
            if ("Image2D".equalsIgnoreCase(usage)) {
                imagesByQuality.putIfAbsent(quality, uri);
                continue;
            }
            if (!"Download3D".equalsIgnoreCase(usage)) continue;
            String lowerUri = uri.toLowerCase(Locale.ROOT);
            Long size = JsonText.number(file, "file_size");
            if ("stl".equals(type) && lowerUri.endsWith(".stl")) { // há pacotes com zip de OBJ rotulado como stl
                formats.add(FileFormat3D.STL);
                if (stl == null) { stl = uri; stlSize = size; }
            } else if ("zip".equals(type) && lowerUri.contains("obj")) {
                formats.add(FileFormat3D.OBJ);
                // Prefere a versão de baixa resolução (mais leve para fatiar)
                if (objZip == null || quality.contains("low")) { objZip = uri; objSize = size; }
            } else if ("glb".equals(type) && !lowerUri.contains("draco")) {
                formats.add(FileFormat3D.GLB);
                if (glb == null) { glb = uri; glbSize = size; }
            }
        }
        if (formats.isEmpty()) {
            return null; // pacote sem arquivo baixável
        }

        String download = stl != null ? stl : objZip != null ? objZip : glb;
        Long downloadSize = stl != null ? stlSize : objZip != null ? objSize : glbSize;
        String thumbnail = firstNonNull(imagesByQuality.get("medium"), imagesByQuality.get("low"),
                imagesByQuality.get("high"), imagesByQuality.get("thumb"));
        List<String> gallery = new ArrayList<>();
        String high = firstNonNull(imagesByQuality.get("high"), thumbnail);
        if (high != null) gallery.add(high);

        String uuid = modelUrl.substring("3d_package:".length());
        return new ExternalModelCandidate(
                ExternalCatalogSource.SMITHSONIAN,
                uuid,
                title != null ? title : "Smithsonian 3D " + uuid.substring(0, 8),
                "Smithsonian Institution",
                "https://www.si.edu/openaccess",
                VOYAGER_URL + modelUrl,
                thumbnail,
                gallery,
                "Digitalização 3D do acervo do Smithsonian Institution, publicada via Smithsonian Open Access (CC0).",
                LICENSE_RAW,
                LicenseClassifier.classify(LICENSE_RAW),
                List.copyOf(formats),
                download,
                download != null ? download.substring(download.lastIndexOf('/') + 1) : null,
                downloadSize,
                VOYAGER_URL + modelUrl,
                List.of("smithsonian", "museu"),
                ExternalModelCandidate.Metrics.NONE,
                stl != null,
                stl != null ? 1 : 0,
                false
        );
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T value : values) {
            if (value != null) return value;
        }
        return null;
    }
}
