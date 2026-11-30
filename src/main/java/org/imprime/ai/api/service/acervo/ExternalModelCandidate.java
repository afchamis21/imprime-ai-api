package org.imprime.ai.api.service.acervo;

import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.FileFormat3D;
import org.imprime.ai.api.model.enums.SafeLicense;

import java.time.Instant;
import java.util.List;

/**
 * Modelo 3D normalizado vindo de uma API externa.
 *
 * @param license            licença segura reconhecida; {@code null} quando a licença original é bloqueada
 * @param downloadUrl        URL pública e direta do arquivo (sem credenciais); {@code null} quando não há
 * @param embedUrl           URL de visualizador 3D embutível (iframe), quando a fonte oferece
 * @param printReady         o modelo foi publicado para impressão 3D e tem arquivo de malha imprimível (STL/3MF/OBJ)
 * @param printableFileCount quantidade de arquivos imprimíveis no projeto (peças)
 * @param serverDownload     o backend consegue baixar o arquivo com a credencial da fonte (ex.: Thingiverse)
 */
public record ExternalModelCandidate(
        ExternalCatalogSource source,
        String externalId,
        String name,
        String author,
        String authorUrl,
        String sourceUrl,
        String thumbnailUrl,
        List<String> imageUrls,
        String description,
        String licenseRaw,
        SafeLicense license,
        List<FileFormat3D> formats,
        String downloadUrl,
        String downloadFileName,
        Long fileSizeBytes,
        String embedUrl,
        List<String> tags,
        Metrics metrics,
        boolean printReady,
        int printableFileCount,
        boolean serverDownload
) {
    public static final List<FileFormat3D> PRINTABLE_FORMATS = List.of(FileFormat3D.THREE_MF, FileFormat3D.STL, FileFormat3D.OBJ);

    public boolean isSafe() {
        return license != null;
    }

    public FileFormat3D primaryFormat() {
        if (formats == null || formats.isEmpty()) {
            return FileFormat3D.STL;
        }
        for (FileFormat3D preferred : List.of(FileFormat3D.STL, FileFormat3D.THREE_MF, FileFormat3D.OBJ, FileFormat3D.GLB)) {
            if (formats.contains(preferred)) {
                return preferred;
            }
        }
        return formats.getFirst();
    }

    public boolean hasFileForImport() {
        return downloadUrl != null || serverDownload;
    }

    public String key() {
        return source.getCode() + ":" + externalId;
    }

    public static boolean hasPrintableFormat(List<FileFormat3D> formats) {
        return formats != null && formats.stream().anyMatch(PRINTABLE_FORMATS::contains);
    }

    /** Métricas de popularidade da fonte. Campos nulos quando a fonte não informa. */
    public record Metrics(Long likes, Long downloads, Long makes, Long views, Instant publishedAt, boolean featured) {
        public static final Metrics NONE = new Metrics(null, null, null, null, null, false);

        /**
         * Pontuação de "mais recomendados": impressões feitas pela comunidade pesam mais que curtidas,
         * que pesam mais que downloads e visitas. Destaques da curadoria da fonte recebem bônus.
         */
        public double recommendationScore() {
            return 4.0 * nz(makes) + 2.0 * nz(likes) + 0.25 * nz(downloads) + 0.01 * nz(views) + (featured ? 250 : 0);
        }

        private static long nz(Long value) {
            return value == null ? 0 : value;
        }
    }
}
