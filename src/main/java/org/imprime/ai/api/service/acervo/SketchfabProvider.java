package org.imprime.ai.api.service.acervo;

import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.config.ExternalCatalogProperties;
import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.FileFormat3D;
import org.imprime.ai.api.model.enums.SafeLicense;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Sketchfab Data API v3 — busca pública, filtrada no servidor por licença (cc0 / by) e "downloadable".
 * O acervo é voltado a visualização (escaneamentos, arte, games) e só entrega GLB/glTF, sem STL/3MF;
 * por isso fica fora do modo "Somente prontos para imprimir".
 */
@Component
@RequiredArgsConstructor
public class SketchfabProvider implements ExternalModelProvider {
    private static final String BASE_URL = "https://api.sketchfab.com/v3";

    private final ExternalHttpClient http;
    private final ExternalCatalogProperties properties;

    @Override
    public ExternalCatalogSource source() {
        return ExternalCatalogSource.SKETCHFAB;
    }

    @Override
    public boolean isConfigured() {
        return true;
    }

    @Override
    public String skipReason(SearchOptions options) {
        return options.printableOnly()
                ? "Oculto: o Sketchfab só oferece GLB (visualização), sem STL/3MF prontos para imprimir."
                : null;
    }

    @Override
    public SearchPage search(SearchOptions options) {
        List<List<ExternalModelCandidate>> perLicense = new ArrayList<>();
        int blocked = 0;
        boolean hasMore = false;

        for (SafeLicense license : options.licenses()) {
            UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(BASE_URL + "/search")
                    .queryParam("type", "models")
                    .queryParam("downloadable", "true")
                    .queryParam("license", license == SafeLicense.CC0 ? "cc0" : "by")
                    .queryParam("count", options.pageSize())
                    .queryParam("cursor", options.page() * options.pageSize())
                    .queryParamIfPresent("q", Optional.ofNullable(options.query()).filter(q -> !q.isBlank()));
            if (options.featuredOnly()) {
                builder.queryParam("staffpicked", "true");
            }
            String sortBy = sortParam(options.sort());
            if (sortBy != null) {
                builder.queryParam("sort_by", sortBy);
            }
            JsonNode body = http.getJsonCached(builder.encode().build().toUri(), authHeaders());
            List<ExternalModelCandidate> items = new ArrayList<>();
            for (JsonNode result : body.path("results")) {
                ExternalModelCandidate candidate = toCandidate(result);
                // Defesa em profundidade: mesmo com o filtro da API, reclassificamos o rótulo devolvido.
                if (!candidate.isSafe()) {
                    blocked++;
                    continue;
                }
                items.add(candidate);
            }
            perLicense.add(items);
            hasMore = hasMore || JsonText.text(body, "next") != null;
        }

        return new SearchPage(interleave(perLicense), blocked, hasMore, null);
    }

    @Override
    public Optional<ExternalModelCandidate> fetch(String externalId) {
        if (externalId == null || !externalId.matches("[a-fA-F0-9]{16,64}")) {
            return Optional.empty();
        }
        JsonNode body = http.getJson(URI.create(BASE_URL + "/models/" + externalId), authHeaders());
        if (body == null || JsonText.text(body, "uid") == null) {
            return Optional.empty();
        }
        return Optional.of(toCandidate(body));
    }

    private ExternalModelCandidate toCandidate(JsonNode node) {
        String licenseLabel = JsonText.text(node.path("license"), "label");
        List<String> images = new ArrayList<>();
        String thumbnail = null;
        List<JsonNode> thumbs = new ArrayList<>();
        node.path("thumbnails").path("images").forEach(thumbs::add);
        thumbs.sort(Comparator.comparingLong(t -> t.path("width").asLong()));
        for (JsonNode t : thumbs) {
            if (thumbnail == null && t.path("width").asLong() >= 640) {
                thumbnail = JsonText.text(t, "url");
            }
        }
        if (!thumbs.isEmpty()) {
            String largest = JsonText.text(thumbs.getLast(), "url");
            if (thumbnail == null) thumbnail = largest;
            if (largest != null) images.add(largest);
        }

        List<String> tags = new ArrayList<>();
        for (JsonNode tag : node.path("tags")) {
            String name = JsonText.text(tag, "name");
            if (name != null && tags.size() < 15) tags.add(name);
        }

        JsonNode user = node.path("user");
        ExternalModelCandidate.Metrics metrics = new ExternalModelCandidate.Metrics(
                JsonText.number(node, "likeCount"),
                JsonText.number(node, "downloadCount"),
                null,
                JsonText.number(node, "viewCount"),
                ThingiverseProvider.parseInstant(JsonText.text(node, "publishedAt") != null
                        ? JsonText.text(node, "publishedAt") + (JsonText.text(node, "publishedAt").endsWith("Z") ? "" : "Z")
                        : null),
                JsonText.text(node, "staffpickedAt") != null
        );
        return new ExternalModelCandidate(
                ExternalCatalogSource.SKETCHFAB,
                JsonText.text(node, "uid"),
                JsonText.text(node, "name"),
                Optional.ofNullable(JsonText.text(user, "displayName")).orElse(JsonText.text(user, "username")),
                JsonText.text(user, "profileUrl"),
                JsonText.text(node, "viewerUrl"),
                thumbnail,
                images,
                JsonText.plain(JsonText.text(node, "description")),
                licenseLabel,
                LicenseClassifier.classify(licenseLabel),
                List.of(FileFormat3D.GLB),
                null,
                null,
                JsonText.number(node.path("archives").path("glb"), "size"),
                JsonText.text(node, "embedUrl"),
                tags,
                metrics,
                false,
                0,
                false
        );
    }

    private static String sortParam(AcervoSort sort) {
        return switch (sort == null ? AcervoSort.RECOMMENDED : sort) {
            case RELEVANCE -> null;
            case NEWEST -> "-publishedAt";
            case DOWNLOADS -> "-viewCount";
            case RECOMMENDED, LIKES, MAKES -> "-likeCount";
        };
    }

    private Map<String, String> authHeaders() {
        String token = properties.getSketchfabApiToken();
        return token == null || token.isBlank() ? Map.of() : Map.of("Authorization", "Token " + token.trim());
    }

    static List<ExternalModelCandidate> interleave(List<List<ExternalModelCandidate>> lists) {
        List<ExternalModelCandidate> merged = new ArrayList<>();
        int max = lists.stream().mapToInt(List::size).max().orElse(0);
        for (int i = 0; i < max; i++) {
            for (List<ExternalModelCandidate> list : lists) {
                if (i < list.size()) merged.add(list.get(i));
            }
        }
        return merged;
    }
}
