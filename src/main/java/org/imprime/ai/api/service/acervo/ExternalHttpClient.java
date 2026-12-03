package org.imprime.ai.api.service.acervo;

import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.ExternalCatalogProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Cliente HTTP compartilhado (timeouts curtos + cache TTL) para as APIs públicas de modelos 3D.
 */
@Slf4j
@Component
public class ExternalHttpClient {
    private static final String USER_AGENT = "ImprimeAI-Acervo/1.0";

    private final RestClient restClient;
    private final Duration cacheTtl;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public ExternalHttpClient(ExternalCatalogProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(Math.max(1, properties.getConnectTimeoutSeconds())));
        factory.setReadTimeout(Duration.ofSeconds(Math.max(1, properties.getReadTimeoutSeconds())));
        this.restClient = RestClient.builder()
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.USER_AGENT, USER_AGENT)
                .build();
        this.cacheTtl = Duration.ofMinutes(Math.max(1, properties.getCacheTtlMinutes()));
    }

    public JsonNode getJson(URI uri, Map<String, String> headers) {
        return restClient.get()
                .uri(uri)
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .headers(h -> {
                    if (headers != null) {
                        headers.forEach(h::set);
                    }
                })
                .exchange((request, response) -> {
                    MediaType type = response.getHeaders().getContentType();
                    if (response.getStatusCode().is2xxSuccessful() && type != null && type.isCompatibleWith(MediaType.TEXT_HTML)) {
                        // Desafio do Cloudflare ou página de erro: nunca é uma resposta válida da API.
                        throw new ExternalSourceException("A fonte devolveu uma página HTML em vez de JSON (bloqueio anti-robô ou credencial ausente).");
                    }
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new ExternalSourceException(response.getStatusCode().value());
                    }
                    return response.bodyTo(JsonNode.class);
                });
    }

    public JsonNode getJsonCached(URI uri, Map<String, String> headers) {
        return cached("GET " + uri, cacheTtl, () -> getJson(uri, headers));
    }

    /**
     * Baixa um arquivo binário seguindo redirecionamentos, abortando se passar de {@code maxBytes}.
     */
    public byte[] getBytes(URI uri, Map<String, String> headers, long maxBytes) {
        return restClient.get()
                .uri(uri)
                .headers(h -> {
                    if (headers != null) {
                        headers.forEach(h::set);
                    }
                })
                .exchange((request, response) -> {
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new ExternalSourceException(response.getStatusCode().value());
                    }
                    long declared = response.getHeaders().getContentLength();
                    if (declared > maxBytes) {
                        throw new ExternalSourceException("Arquivo maior que o limite de importação.");
                    }
                    return readLimited(response.getBody(), maxBytes);
                });
    }

    private static byte[] readLimited(InputStream in, long maxBytes) throws IOException {
        try (in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[64 * 1024];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new ExternalSourceException("Arquivo maior que o limite de importação.");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    @SuppressWarnings("unchecked")
    public <T> T cached(String key, Duration ttl, Supplier<T> loader) {
        long now = System.currentTimeMillis();
        CacheEntry entry = cache.get(key);
        if (entry != null && entry.expiresAt > now) {
            return (T) entry.value;
        }
        T value = loader.get();
        if (value != null) {
            if (cache.size() > 2_000) {
                cache.entrySet().removeIf(e -> e.getValue().expiresAt <= now);
            }
            cache.put(key, new CacheEntry(value, now + ttl.toMillis()));
        }
        return value;
    }

    public Duration defaultTtl() {
        return cacheTtl;
    }

    private record CacheEntry(Object value, long expiresAt) {
    }

    /** Falha de comunicação com uma fonte externa, com status HTTP quando houver. */
    public static class ExternalSourceException extends RestClientException {
        private final int status;

        public ExternalSourceException(int status) {
            super("HTTP " + status);
            this.status = status;
        }

        public ExternalSourceException(String message) {
            super(message);
            this.status = 0;
        }

        public int getStatus() {
            return status;
        }
    }
}
