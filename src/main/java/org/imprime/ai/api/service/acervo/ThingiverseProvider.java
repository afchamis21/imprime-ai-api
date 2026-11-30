package org.imprime.ai.api.service.acervo;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.ExternalCatalogProperties;
import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.FileFormat3D;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Thingiverse REST API — a maior biblioteca de modelos feitos para impressão 3D.
 * A busca não devolve a licença, então cada resultado é reconsultado em {@code /things/{id}} (licença,
 * métricas) e {@code /things/{id}/files} (formatos) antes de aparecer no painel.
 * Com o App Token, o backend baixa o arquivo principal e o guarda no storage do marketplace.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ThingiverseProvider implements ExternalModelProvider {
    private static final String BASE_URL = "https://api.thingiverse.com";
    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();

    private final ExternalHttpClient http;
    private final ExternalCatalogProperties properties;

    @Override
    public ExternalCatalogSource source() {
        return ExternalCatalogSource.THINGIVERSE;
    }

    @Override
    public boolean isConfigured() {
        String token = properties.getThingiverseAppToken();
        return token != null && !token.isBlank();
    }

    @Override
    public String unavailableReason() {
        return "Configure THINGIVERSE_APP_TOKEN no .env do backend (token gratuito em thingiverse.com/apps/create).";
    }

    @Override
    public SearchPage search(SearchOptions options) {
        String term = options.query() == null ? "" : options.query().trim();
        URI uri = UriComponentsBuilder.fromUriString(BASE_URL)
                .path("/search/" + UriUtils.encodePathSegment(term, StandardCharsets.UTF_8))
                .queryParam("type", "things")
                .queryParam("per_page", options.pageSize())
                .queryParam("page", options.page() + 1)
                .queryParam("sort", sortParam(options.sort(), term.isEmpty()))
                .build(true)
                .toUri();
        JsonNode body = http.getJsonCached(uri, authHeaders());
        long total = Optional.ofNullable(JsonText.number(body, "total")).orElse(0L);

        List<CompletableFuture<ExternalModelCandidate>> futures = new ArrayList<>();
        for (JsonNode hit : body.path("hits")) {
            String id = JsonText.text(hit, "id");
            if (id == null) continue;
            futures.add(CompletableFuture.supplyAsync(() -> fetchCached(id).orElse(null), EXECUTOR)
                    .exceptionally(ex -> {
                        log.warn("Thingiverse: falha ao verificar o item {}: {}", id, ex.getMessage());
                        return null;
                    }));
        }

        List<ExternalModelCandidate> items = new ArrayList<>();
        int blocked = 0;
        for (CompletableFuture<ExternalModelCandidate> future : futures) {
            ExternalModelCandidate candidate = future.join();
            if (candidate == null) continue;
            if (!candidate.isSafe()) {
                blocked++;
                continue;
            }
            items.add(candidate);
        }
        return new SearchPage(items, blocked, (long) (options.page() + 1) * options.pageSize() < total, total);
    }

    @Override
    public Optional<ExternalModelCandidate> fetch(String externalId) {
        if (externalId == null || !externalId.matches("\\d{1,12}")) {
            return Optional.empty();
        }
        JsonNode thing = http.getJson(URI.create(BASE_URL + "/things/" + externalId), authHeaders());
        if (thing == null || JsonText.text(thing, "id") == null) {
            return Optional.empty();
        }
        return Optional.of(toCandidate(thing, files(externalId)));
    }

    @Override
    public Optional<DownloadedFile> download(ExternalModelCandidate candidate, long maxBytes) {
        JsonNode main = mainPrintableFile(files(candidate.externalId()));
        if (main == null) {
            return Optional.empty();
        }
        String fileId = JsonText.text(main, "id");
        String url = Optional.ofNullable(JsonText.text(main, "download_url"))
                .orElse(BASE_URL + "/files/" + fileId + "/download");
        URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || !uri.getHost().toLowerCase().endsWith("thingiverse.com")) {
            return Optional.empty();
        }
        byte[] content = http.getBytes(uri, authHeaders(), maxBytes);
        String name = Objects.requireNonNullElse(JsonText.text(main, "name"), "modelo-" + candidate.externalId() + ".stl");
        return Optional.of(new DownloadedFile(content, name, "application/octet-stream"));
    }

    private JsonNode files(String id) {
        return http.cached("thingiverse:files:" + id, http.defaultTtl(),
                () -> http.getJson(URI.create(BASE_URL + "/things/" + id + "/files"), authHeaders()));
    }

    private Optional<ExternalModelCandidate> fetchCached(String id) {
        return http.cached("thingiverse:" + id, http.defaultTtl(), () -> fetch(id));
    }

    /** Arquivo principal: 3MF (pode conter todas as peças e placas) > maior STL > maior OBJ. */
    static JsonNode mainPrintableFile(JsonNode files) {
        if (files == null) return null;
        List<JsonNode> printable = new ArrayList<>();
        files.forEach(printable::add);
        for (FileFormat3D preferred : ExternalModelCandidate.PRINTABLE_FORMATS) {
            Optional<JsonNode> best = printable.stream()
                    .filter(f -> preferred == JsonText.formatFromFilename(JsonText.text(f, "name")))
                    .max(Comparator.comparingLong(f -> f.path("size").asLong()));
            if (best.isPresent()) return best.get();
        }
        return null;
    }

    private ExternalModelCandidate toCandidate(JsonNode thing, JsonNode files) {
        Set<FileFormat3D> formats = new LinkedHashSet<>();
        long totalSize = 0L;
        int printableCount = 0;
        if (files != null) {
            for (JsonNode file : files) {
                FileFormat3D format = JsonText.formatFromFilename(JsonText.text(file, "name"));
                if (format == null) continue;
                formats.add(format);
                if (ExternalModelCandidate.PRINTABLE_FORMATS.contains(format)) {
                    printableCount++;
                    totalSize += file.path("size").asLong();
                }
            }
        }
        JsonNode main = mainPrintableFile(files);

        List<String> images = new ArrayList<>();
        String thumbnail = null;
        for (JsonNode size : thing.path("default_image").path("sizes")) {
            String url = JsonText.text(size, "url");
            if ("display".equals(JsonText.text(size, "type")) && "large".equals(JsonText.text(size, "size")) && url != null) {
                thumbnail = url;
                images.add(url);
            }
        }
        if (thumbnail == null) {
            thumbnail = Optional.ofNullable(JsonText.text(thing, "preview_image")).orElse(JsonText.text(thing, "thumbnail"));
        }

        List<String> tags = new ArrayList<>();
        for (JsonNode tag : thing.path("tags")) {
            String name = JsonText.text(tag, "name");
            if (name != null && tags.size() < 15) tags.add(name);
        }

        String license = JsonText.text(thing, "license");
        JsonNode creator = thing.path("creator");
        String description = Optional.ofNullable(JsonText.text(thing, "description"))
                .orElse(JsonText.text(thing, "description_html"));
        String instructions = JsonText.text(thing, "instructions");
        String fullDescription = JsonText.plain(description);
        if (instructions != null && !instructions.isBlank()) {
            fullDescription = (fullDescription != null ? fullDescription + "\n\n" : "")
                    + "Instruções de impressão: " + JsonText.plain(instructions);
        }

        ExternalModelCandidate.Metrics metrics = new ExternalModelCandidate.Metrics(
                JsonText.number(thing, "like_count"),
                JsonText.number(thing, "download_count"),
                Optional.ofNullable(JsonText.number(thing, "make_count")).orElse(JsonText.number(thing, "makes_count")),
                JsonText.number(thing, "view_count"),
                parseInstant(JsonText.text(thing, "added")),
                thing.path("is_featured").asBoolean(false)
        );

        return new ExternalModelCandidate(
                ExternalCatalogSource.THINGIVERSE,
                JsonText.text(thing, "id"),
                JsonText.text(thing, "name"),
                Optional.ofNullable(JsonText.text(creator, "name")).orElse(JsonText.text(creator, "first_name")),
                JsonText.text(creator, "public_url"),
                Objects.requireNonNullElse(JsonText.text(thing, "public_url"),
                        "https://www.thingiverse.com/thing:" + JsonText.text(thing, "id")),
                thumbnail,
                images,
                fullDescription,
                license,
                LicenseClassifier.classify(license),
                List.copyOf(formats),
                null,
                main != null ? JsonText.text(main, "name") : null,
                main != null ? main.path("size").asLong() : (totalSize > 0 ? totalSize : null),
                null,
                tags,
                metrics,
                printableCount > 0,
                printableCount,
                main != null
        );
    }

    private static String sortParam(AcervoSort sort, boolean emptyQuery) {
        return switch (sort == null ? AcervoSort.RECOMMENDED : sort) {
            case RELEVANCE -> emptyQuery ? "popular" : "relevant";
            case NEWEST -> "newest";
            case MAKES -> "makes";
            case RECOMMENDED, DOWNLOADS, LIKES -> "popular";
        };
    }

    static Instant parseInstant(String value) {
        if (value == null) return null;
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException ex) {
            try {
                return Instant.parse(value);
            } catch (DateTimeParseException ignored) {
                return null;
            }
        }
    }

    private Map<String, String> authHeaders() {
        return Map.of("Authorization", "Bearer " + Objects.requireNonNullElse(properties.getThingiverseAppToken(), "").trim());
    }
}
