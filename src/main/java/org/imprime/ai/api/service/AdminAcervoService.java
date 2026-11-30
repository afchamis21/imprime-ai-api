package org.imprime.ai.api.service;

import org.imprime.ai.api.http.request.admin.AdminAcervoImportRequest;
import org.imprime.ai.api.http.response.admin.AdminAcervoResponses;
import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.FileFormat3D;
import org.imprime.ai.api.model.enums.SafeLicense;
import org.imprime.ai.api.service.acervo.AcervoSort;

import java.util.Set;

public interface AdminAcervoService {
    AdminAcervoResponses.SearchResult search(SearchFilters filters);

    AdminAcervoResponses.Item getItem(ExternalCatalogSource source, String externalId);

    AdminAcervoResponses.ImportResult importItems(AdminAcervoImportRequest request);

    AdminAcervoResponses.Stats getStats();

    AdminAcervoResponses.SyncResult syncNow();

    /**
     * @param printableOnly somente modelos publicados para impressão, com arquivo STL/3MF/OBJ
     * @param featuredOnly  somente destaques da curadoria da fonte
     * @param minLikes      curtidas mínimas (fontes sem métrica ficam de fora quando > 0)
     * @param hideImported  oculta o que já está no acervo
     */
    record SearchFilters(
            String query,
            ExternalCatalogSource source,
            Set<SafeLicense> licenses,
            Set<FileFormat3D> formats,
            AcervoSort sort,
            boolean printableOnly,
            boolean featuredOnly,
            long minLikes,
            boolean hideImported,
            int page,
            int size
    ) {
    }
}
