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
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * MyMiniFactory API v2 (spec oficial: github.com/MyMiniFactory/api-documentation). Plataforma dedicada a
 * modelos para impressão 3D. A licença vem como flags booleanas; só aceitamos objetos que permitem
 * <b>uso comercial</b>, <b>remix</b> e <b>compartilhamento</b>, e que não são da loja (pagos).
 * Com chave de API o download dos arquivos não é liberado (exige OAuth do usuário): o modelo é importado
 * com metadados e fica em revisão até o arquivo ser anexado.
 */
@Component
@RequiredArgsConstructor
public class MyMiniFactoryProvider implements ExternalModelProvider {
    private static final String BASE_URL = "https://www.myminifactory.com/api/v2";

    private final ExternalHttpClient http;
    private final ExternalCatalogProperties properties;

    @Override
    public ExternalCatalogSource source() {
        return ExternalCatalogSource.MYMINIFACTORY;
    }

    @Override
    public boolean isConfigured() {
        String key = properties.getMyMiniFactoryApiKey();
        return key != null && !key.isBlank();
    }

    @Override
    public String unavailableReason() {
        return "Configure MYMINIFACTORY_API_KEY no .env do backend (chave gratuita em myminifactory.com/settings/developer).";
    }

    @Override
    public SearchPage search(SearchOptions options) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(BASE_URL + "/search")
                .queryParam("q", options.query() == null ? "" : options.query().trim())
                .queryParam("page", options.page() + 1)
                .queryParam("per_page", options.pageSize())
                // Filtros de licença do próprio MMF; reverificamos as flags em cada objeto abaixo.
                .queryParam("commercial_use", 1)
                .queryParam("remix", 1)
                .queryParam("key", properties.getMyMiniFactoryApiKey().trim());
        String sort = sortParam(options.sort());
        if (sort != null) {
            builder.queryParam("sort", sort).queryParam("order", "desc");
        }
        if (options.featuredOnly()) {
            builder.queryParam("featured", 1);
        }
        JsonNode body = http.getJsonCached(builder.encode().build().toUri(), Map.of());
        long total = Optional.ofNullable(JsonText.number(body, "total_count")).orElse(0L);

        List<ExternalModelCandidate> items = new ArrayList<>();
        int blocked = 0;
        for (JsonNode object : body.path("items")) {
            ExternalModelCandidate candidate = toCandidate(object);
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
        URI uri = UriComponentsBuilder.fromUriString(BASE_URL + "/objects/" + externalId)
                .queryParam("key", properties.getMyMiniFactoryApiKey().trim())
                .encode().build().toUri();
        JsonNode object = http.getJson(uri, Map.of());
        if (object == null || JsonText.text(object, "id") == null) {
            return Optional.empty();
        }
        return Optional.of(toCandidate(object));
    }

    private ExternalModelCandidate toCandidate(JsonNode object) {
        Map<String, Boolean> flags = new HashMap<>();
        for (JsonNode license : object.path("licenses")) {
            String type = JsonText.text(license, "type");
            if (type != null) flags.put(type.toLowerCase(), license.path("value").asBoolean(false));
        }
        SafeLicense license = classifyFlags(flags);

        Set<FileFormat3D> formats = new LinkedHashSet<>();
        int printableCount = 0;
        long totalSize = 0;
        for (JsonNode file : object.path("files")) {
            FileFormat3D format = JsonText.formatFromFilename(JsonText.text(file, "filename"));
            if (format == null) continue;
            formats.add(format);
            if (ExternalModelCandidate.PRINTABLE_FORMATS.contains(format)) {
                printableCount++;
                try {
                    totalSize += Long.parseLong(Optional.ofNullable(JsonText.text(file, "size")).orElse("0"));
                } catch (NumberFormatException ignored) {
                    // tamanho opcional
                }
            }
        }
        boolean filesListed = object.path("files").size() > 0;
        if (formats.isEmpty()) {
            formats.add(FileFormat3D.STL); // MMF só publica arquivos para impressão; STL é o padrão da plataforma
        }

        List<String> images = new ArrayList<>();
        String thumbnail = null;
        for (JsonNode image : object.path("images")) {
            String standard = Optional.ofNullable(JsonText.text(image.path("standard"), "url"))
                    .orElse(JsonText.text(image.path("original"), "url"));
            if (standard == null) continue;
            if (image.path("is_primary").asBoolean(false) || thumbnail == null) {
                thumbnail = standard;
            }
            if (images.size() < 8) images.add(standard);
        }

        List<String> tags = new ArrayList<>();
        for (JsonNode tag : object.path("tags")) {
            String value = JsonText.text(tag);
            if (value != null && tags.size() < 15) tags.add(value);
        }

        String description = JsonText.plain(JsonText.text(object, "description"));
        String printing = JsonText.plain(JsonText.text(object, "printing_details"));
        if (printing != null) {
            description = (description != null ? description + "\n\n" : "") + "Instruções de impressão: " + printing;
        }

        JsonNode designer = object.path("designer");
        ExternalModelCandidate.Metrics metrics = new ExternalModelCandidate.Metrics(
                JsonText.number(object, "likes"),
                null,
                null,
                JsonText.number(object, "views"),
                ThingiverseProvider.parseInstant(JsonText.text(object, "published_at")),
                object.path("featured").asBoolean(false)
        );

        String id = JsonText.text(object, "id");
        return new ExternalModelCandidate(
                ExternalCatalogSource.MYMINIFACTORY,
                id,
                JsonText.text(object, "name"),
                Optional.ofNullable(JsonText.text(designer, "name")).orElse(JsonText.text(designer, "username")),
                JsonText.text(designer, "profile_url"),
                Optional.ofNullable(JsonText.text(object, "url")).orElse("https://www.myminifactory.com/object/" + id),
                thumbnail,
                images,
                description,
                describeFlags(flags, JsonText.text(object, "license")),
                license,
                List.copyOf(formats),
                null,
                null,
                totalSize > 0 ? totalSize : null,
                null,
                tags,
                metrics,
                !filesListed || printableCount > 0,
                filesListed ? printableCount : 1,
                false
        );
    }

    /**
     * Mapeia as flags do MMF para a nossa política: exige uso comercial + remix + compartilhamento e
     * bloqueia licença de loja. Sempre tratamos como "atribuição" (CC-BY), mantendo o crédito ao designer.
     */
    static SafeLicense classifyFlags(Map<String, Boolean> flags) {
        boolean commercial = Boolean.TRUE.equals(flags.get("commercial-use"));
        boolean remix = Boolean.TRUE.equals(flags.get("remix"));
        boolean share = Boolean.TRUE.equals(flags.get("share"));
        boolean store = Boolean.TRUE.equals(flags.get("store"));
        return commercial && remix && share && !store ? SafeLicense.CC_BY : null;
    }

    private static String describeFlags(Map<String, Boolean> flags, String licenseText) {
        if (flags.isEmpty()) {
            return licenseText != null ? licenseText : "Licença não informada pela MyMiniFactory";
        }
        return "MyMiniFactory — uso comercial: " + yesNo(flags.get("commercial-use"))
                + ", remix: " + yesNo(flags.get("remix"))
                + ", compartilhamento: " + yesNo(flags.get("share"))
                + ", menção ao designer: " + yesNo(flags.get("mention"))
                + (Boolean.TRUE.equals(flags.get("store")) ? ", licença de loja (paga)" : "");
    }

    private static String yesNo(Boolean value) {
        return Boolean.TRUE.equals(value) ? "sim" : "não";
    }

    private static String sortParam(AcervoSort sort) {
        return switch (sort == null ? AcervoSort.RECOMMENDED : sort) {
            case RELEVANCE -> null;
            case NEWEST -> "date";
            case RECOMMENDED, DOWNLOADS, LIKES, MAKES -> "popularity";
        };
    }
}
