package org.imprime.ai.api.controller.admin;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.http.auth.RequireAdmin;
import org.imprime.ai.api.http.request.admin.AdminAcervoImportRequest;
import org.imprime.ai.api.http.response.BaseResponse;
import org.imprime.ai.api.http.response.admin.AdminAcervoResponses;
import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.FileFormat3D;
import org.imprime.ai.api.model.enums.SafeLicense;
import org.imprime.ai.api.service.AdminAcervoService;
import org.imprime.ai.api.service.acervo.AcervoSort;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/acervo")
@RequireAdmin
@Tag(name = "Admin — Importador de Acervo 3D",
        description = "Busca em APIs externas (Thingiverse, Sketchfab, Smithsonian, NASA), filtro estrito CC0/CC-BY e importação")
public class AdminAcervoController {
    private final AdminAcervoService acervoService;

    @Operation(summary = "Buscar modelos externos com licença segura para uso comercial (NC/ND/SA bloqueados)")
    @GetMapping("/search")
    public ResponseEntity<BaseResponse<AdminAcervoResponses.SearchResult>> search(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) ExternalCatalogSource source,
            @RequestParam(required = false) Set<SafeLicense> licenses,
            @RequestParam(required = false) Set<FileFormat3D> formats,
            @RequestParam(defaultValue = "RECOMMENDED") AcervoSort sort,
            @RequestParam(defaultValue = "true") boolean printableOnly,
            @RequestParam(defaultValue = "false") boolean featuredOnly,
            @RequestParam(defaultValue = "0") long minLikes,
            @RequestParam(defaultValue = "false") boolean hideImported,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "24") int size
    ) {
        return BaseResponse.ok(acervoService.search(new AdminAcervoService.SearchFilters(
                q, source, licenses, formats, sort, printableOnly, featuredOnly, minLikes, hideImported, page, size)));
    }

    @Operation(summary = "Detalhar e reverificar um modelo externo")
    @GetMapping("/items/{source}/{externalId}")
    public ResponseEntity<BaseResponse<AdminAcervoResponses.Item>> getItem(
            @PathVariable ExternalCatalogSource source,
            @PathVariable String externalId
    ) {
        return BaseResponse.ok(acervoService.getItem(source, externalId));
    }

    @Operation(summary = "Importar modelos selecionados para o acervo do marketplace")
    @PostMapping("/import")
    public ResponseEntity<BaseResponse<AdminAcervoResponses.ImportResult>> importItems(
            @Valid @RequestBody AdminAcervoImportRequest request
    ) {
        return BaseResponse.ok(acervoService.importItems(request));
    }

    @Operation(summary = "Contadores do acervo importado e status das fontes")
    @GetMapping("/stats")
    public ResponseEntity<BaseResponse<AdminAcervoResponses.Stats>> getStats() {
        return BaseResponse.ok(acervoService.getStats());
    }

    @Operation(summary = "Sincronizar agora: revalida a licença dos modelos importados direto na fonte")
    @PostMapping("/sync")
    public ResponseEntity<BaseResponse<AdminAcervoResponses.SyncResult>> syncNow() {
        return BaseResponse.ok(acervoService.syncNow());
    }
}
