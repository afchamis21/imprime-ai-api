package org.imprime.ai.api.service.acervo;

import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.SafeLicense;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Contrato comum das fontes externas do Importador de Acervo 3D.
 * Cada implementação é responsável por normalizar a resposta e classificar a licença de forma estrita.
 */
public interface ExternalModelProvider {
    ExternalCatalogSource source();

    boolean isConfigured();

    /** Motivo exibido no painel quando {@link #isConfigured()} é falso. */
    default String unavailableReason() {
        return null;
    }

    /**
     * Quando a fonte não consegue atender as opções pedidas (ex.: só tem GLB e o filtro exige arquivos
     * prontos para impressão), devolve o motivo para o painel e a busca nessa fonte é pulada.
     */
    default String skipReason(SearchOptions options) {
        return null;
    }

    SearchPage search(SearchOptions options);

    /** Busca (e reverifica) um item individual direto na fonte. */
    Optional<ExternalModelCandidate> fetch(String externalId);

    /**
     * Baixa o arquivo principal imprimível usando a credencial da fonte, para guardar no storage do marketplace.
     * Fontes com URL pública ({@link ExternalModelCandidate#downloadUrl()}) não precisam implementar.
     */
    default Optional<DownloadedFile> download(ExternalModelCandidate candidate, long maxBytes) {
        return Optional.empty();
    }

    record SearchOptions(
            String query,
            Set<SafeLicense> licenses,
            AcervoSort sort,
            boolean printableOnly,
            boolean featuredOnly,
            int page,
            int pageSize
    ) {
    }

    /**
     * @param items        apenas itens com licença segura e dentro do filtro de licenças pedido
     * @param blockedCount itens descartados por licença NC/ND/SA/desconhecida
     */
    record SearchPage(List<ExternalModelCandidate> items, int blockedCount, boolean hasMore, Long totalAvailable) {
        public static SearchPage empty() {
            return new SearchPage(List.of(), 0, false, 0L);
        }
    }

    record DownloadedFile(byte[] content, String filename, String contentType) {
    }
}
