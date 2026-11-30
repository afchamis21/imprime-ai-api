package org.imprime.ai.api.service.acervo;

import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.config.ExternalCatalogProperties;
import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.FileFormat3D;
import org.imprime.ai.api.model.enums.SafeLicense;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Repositório oficial nasa/NASA-3D-Resources (GitHub), pasta "3D Printing" — modelos prontos para impressão.
 * Material da NASA não é protegido por copyright nos EUA; tratamos como domínio público (CC0),
 * lembrando que logos/insígnias da NASA não podem sugerir endosso.
 */
@Component
@RequiredArgsConstructor
public class NasaProvider implements ExternalModelProvider {
    private static final String TREE_URL = "https://api.github.com/repos/nasa/NASA-3D-Resources/git/trees/master?recursive=1";
    private static final String RAW_BASE = "https://raw.githubusercontent.com/nasa/NASA-3D-Resources/master/";
    private static final String TREE_BASE = "https://github.com/nasa/NASA-3D-Resources/tree/master/";
    private static final String PRINT_FOLDER = "3D Printing/";
    private static final String LICENSE_RAW = "Public Domain — NASA Media Usage Guidelines (sem copyright nos EUA)";

    private final ExternalHttpClient http;
    private final ExternalCatalogProperties properties;

    @Override
    public ExternalCatalogSource source() {
        return ExternalCatalogSource.NASA;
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
        List<String> tokens = tokenize(options.query());
        List<ExternalModelCandidate> matches = catalog().stream()
                .filter(c -> tokens.isEmpty() || tokens.stream().allMatch(t -> normalize(c.name()).contains(t)))
                .toList();
        int from = Math.min(matches.size(), page * pageSize);
        int to = Math.min(matches.size(), from + pageSize);
        return new SearchPage(matches.subList(from, to), 0, to < matches.size(), (long) matches.size());
    }

    @Override
    public Optional<ExternalModelCandidate> fetch(String externalId) {
        return catalog().stream().filter(c -> c.externalId().equals(externalId)).findFirst();
    }

    private List<ExternalModelCandidate> catalog() {
        return http.cached("nasa:catalog", Duration.ofHours(6), this::loadCatalog);
    }

    private List<ExternalModelCandidate> loadCatalog() {
        String token = properties.getGithubToken();
        Map<String, String> headers = token == null || token.isBlank()
                ? Map.of("Accept", "application/vnd.github+json")
                : Map.of("Accept", "application/vnd.github+json", "Authorization", "Bearer " + token.trim());
        JsonNode tree = http.getJson(URI.create(TREE_URL), headers);

        Map<String, List<JsonNode>> byFolder = new LinkedHashMap<>();
        for (JsonNode entry : tree.path("tree")) {
            String path = JsonText.text(entry, "path");
            if (path == null || !"blob".equals(JsonText.text(entry, "type")) || !path.startsWith(PRINT_FOLDER)) continue;
            String relative = path.substring(PRINT_FOLDER.length());
            int slash = relative.indexOf('/');
            if (slash <= 0) continue;
            byFolder.computeIfAbsent(relative.substring(0, slash), k -> new ArrayList<>()).add(entry);
        }

        List<ExternalModelCandidate> result = new ArrayList<>();
        byFolder.forEach((folder, entries) -> {
            JsonNode mainStl = null;
            String image = null;
            long totalSize = 0;
            int stlCount = 0;
            for (JsonNode entry : entries) {
                String path = JsonText.text(entry, "path");
                String lower = path.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".stl")) {
                    stlCount++;
                    totalSize += entry.path("size").asLong();
                    String base = path.substring(path.lastIndexOf('/') + 1);
                    if (mainStl == null || base.equalsIgnoreCase(folder + ".stl")) mainStl = entry;
                } else if (image == null && (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg"))) {
                    image = rawUrl(path);
                }
            }
            if (mainStl == null) return;
            String stlPath = JsonText.text(mainStl, "path");
            String description = "Modelo oficial da NASA pronto para impressão 3D (NASA-3D-Resources)."
                    + (stlCount > 1 ? " Conjunto com " + stlCount + " peças STL; o arquivo principal é importado." : "");
            result.add(new ExternalModelCandidate(
                    ExternalCatalogSource.NASA,
                    folder,
                    folder,
                    "NASA",
                    "https://nasa3d.arc.nasa.gov/",
                    TREE_BASE + UriUtils.encodePath(PRINT_FOLDER + folder, StandardCharsets.UTF_8),
                    image,
                    image != null ? List.of(image) : List.of(),
                    description,
                    LICENSE_RAW,
                    LicenseClassifier.classify(LICENSE_RAW),
                    List.of(FileFormat3D.STL),
                    rawUrl(stlPath),
                    stlPath.substring(stlPath.lastIndexOf('/') + 1),
                    mainStl.path("size").asLong(),
                    null,
                    List.of("nasa", "espaço"),
                    ExternalModelCandidate.Metrics.NONE,
                    true,
                    stlCount,
                    false
            ));
        });
        return result;
    }

    private static String rawUrl(String path) {
        return RAW_BASE + UriUtils.encodePath(path, StandardCharsets.UTF_8);
    }

    private static List<String> tokenize(String query) {
        if (query == null || query.isBlank()) return List.of();
        return Arrays.stream(normalize(query).split("\\s+")).filter(t -> !t.isBlank()).toList();
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
    }
}
