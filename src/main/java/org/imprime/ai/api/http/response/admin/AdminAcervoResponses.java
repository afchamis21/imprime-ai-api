package org.imprime.ai.api.http.response.admin;

import io.swagger.v3.oas.annotations.media.Schema;
import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.SafeLicense;

import java.time.Instant;
import java.util.List;

/**
 * DTOs do Importador de Acervo 3D agrupados em um único arquivo por coesão.
 */
public final class AdminAcervoResponses {
    private AdminAcervoResponses() {
    }

    @Schema(description = "Modelo externo já verificado (somente licenças CC0 / CC-BY)")
    public record Item(
            ExternalCatalogSource source,
            String sourceLabel,
            String externalId,
            String name,
            String author,
            String authorUrl,
            String sourceUrl,
            String thumbnailUrl,
            List<String> imageUrls,
            String description,
            SafeLicense license,
            String licenseLabel,
            String licenseRaw,
            String licenseUrl,
            @Schema(description = "Formatos disponíveis na fonte: STL, 3MF, OBJ, GLB")
            List<String> formats,
            String primaryFormat,
            Long fileSizeBytes,
            @Schema(description = "O arquivo imprimível será baixado e vinculado na importação")
            boolean directDownload,
            @Schema(description = "URL pública do arquivo (somente quando directDownload)")
            String downloadUrl,
            String embedUrl,
            List<String> tags,
            boolean attributionRequired,
            String attributionText,
            boolean alreadyImported,
            String importedModelGuid,
            Long likes,
            Long downloads,
            @Schema(description = "Impressões registradas pela comunidade (makes)")
            Long makes,
            Long views,
            Instant publishedAt,
            @Schema(description = "Destaque da curadoria da fonte (featured / staff pick)")
            boolean featured,
            @Schema(description = "Publicado para impressão 3D, com arquivo STL/3MF/OBJ")
            boolean printReady,
            int printableFileCount
    ) {
    }

    public enum SourceState { OK, UNAVAILABLE, SKIPPED, ERROR }

    public record SourceStatus(
            ExternalCatalogSource source,
            String label,
            SourceState state,
            String message,
            int returnedCount,
            int blockedCount,
            boolean hasMore
    ) {
    }

    public record SearchResult(
            List<Item> items,
            List<SourceStatus> sources,
            int page,
            int size,
            boolean hasMore,
            int blockedCount
    ) {
    }

    public enum ImportOutcome { IMPORTED, ALREADY_IMPORTED, LICENSE_BLOCKED, NOT_FOUND, SOURCE_UNAVAILABLE, FAILED }

    public record ImportItemResult(
            ExternalCatalogSource source,
            String externalId,
            String name,
            ImportOutcome outcome,
            String message,
            String modelGuid,
            boolean fileAttached
    ) {
    }

    public record ImportResult(
            int importedCount,
            int skippedCount,
            int failedCount,
            List<ImportItemResult> results,
            Stats stats
    ) {
    }

    public record SourceCount(
            ExternalCatalogSource source,
            String label,
            long importedCount,
            boolean configured,
            String unavailableReason
    ) {
    }

    public record Stats(
            long importedTotal,
            List<SourceCount> bySource,
            Instant lastLicenseCheckAt
    ) {
    }

    public record SyncResult(
            int checkedCount,
            int stillValidCount,
            int revokedCount,
            int unreachableCount,
            Instant syncedAt,
            Stats stats
    ) {
    }
}
