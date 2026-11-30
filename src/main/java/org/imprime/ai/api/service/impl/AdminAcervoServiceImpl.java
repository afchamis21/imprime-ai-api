package org.imprime.ai.api.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.ExternalCatalogProperties;
import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.request.admin.AdminAcervoImportRequest;
import org.imprime.ai.api.http.response.admin.AdminAcervoResponses;
import org.imprime.ai.api.http.response.admin.AdminAcervoResponses.ImportItemResult;
import org.imprime.ai.api.http.response.admin.AdminAcervoResponses.ImportOutcome;
import org.imprime.ai.api.http.response.admin.AdminAcervoResponses.SourceState;
import org.imprime.ai.api.http.response.admin.AdminAcervoResponses.SourceStatus;
import org.imprime.ai.api.model.FileAsset;
import org.imprime.ai.api.model.Model3D;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.AuditAction;
import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.FileFormat3D;
import org.imprime.ai.api.model.enums.LicenseType;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.ModelModerationStatus;
import org.imprime.ai.api.model.enums.SafeLicense;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.NotFoundException;
import org.imprime.ai.api.repo.db.FileAssetRepository;
import org.imprime.ai.api.repo.db.Model3DRepository;
import org.imprime.ai.api.service.AdminAcervoService;
import org.imprime.ai.api.service.AdminAuditService;
import org.imprime.ai.api.service.FileAssetService;
import org.imprime.ai.api.service.acervo.AcervoSort;
import org.imprime.ai.api.service.acervo.ExternalHttpClient;
import org.imprime.ai.api.service.acervo.ExternalModelCandidate;
import org.imprime.ai.api.service.acervo.ExternalModelProvider;
import org.imprime.ai.api.service.acervo.ExternalModelProvider.SearchPage;
import org.imprime.ai.api.util.JsonCodec;
import org.imprime.ai.api.util.SlugUtil;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

@Slf4j
@Service
public class AdminAcervoServiceImpl implements AdminAcervoService {
    private static final ExecutorService EXECUTOR = Executors.newVirtualThreadPerTaskExecutor();
    private static final int MAX_PAGE_SIZE = 48;
    private static final Set<String> MODEL_CATEGORIES = Set.of(
            "miniatures", "home", "engineering", "tools", "nature", "toys", "fashion", "science", "parts"
    );
    private static final String TARGET_TYPE = "MODEL_3D";

    private final Map<ExternalCatalogSource, ExternalModelProvider> providers;
    private final Model3DRepository model3DRepository;
    private final FileAssetRepository fileAssetRepository;
    private final FileAssetService fileAssetService;
    private final AdminAuditService adminAuditService;
    private final JsonCodec jsonCodec;
    private final ExternalCatalogProperties properties;

    public AdminAcervoServiceImpl(
            List<ExternalModelProvider> providerList,
            Model3DRepository model3DRepository,
            FileAssetRepository fileAssetRepository,
            FileAssetService fileAssetService,
            AdminAuditService adminAuditService,
            JsonCodec jsonCodec,
            ExternalCatalogProperties properties
    ) {
        Map<ExternalCatalogSource, ExternalModelProvider> map = new EnumMap<>(ExternalCatalogSource.class);
        providerList.forEach(p -> map.put(p.source(), p));
        this.providers = map;
        this.model3DRepository = model3DRepository;
        this.fileAssetRepository = fileAssetRepository;
        this.fileAssetService = fileAssetService;
        this.adminAuditService = adminAuditService;
        this.jsonCodec = jsonCodec;
        this.properties = properties;
    }

    // ── Busca ────────────────────────────────────────────────────────────────

    @Override
    public AdminAcervoResponses.SearchResult search(SearchFilters filters) {
        Set<SafeLicense> effectiveLicenses = filters.licenses() == null || filters.licenses().isEmpty()
                ? EnumSet.allOf(SafeLicense.class)
                : EnumSet.copyOf(filters.licenses());
        Set<FileFormat3D> effectiveFormats = filters.formats() == null || filters.formats().isEmpty()
                ? null
                : EnumSet.copyOf(filters.formats());
        AcervoSort sort = filters.sort() != null ? filters.sort() : AcervoSort.RECOMMENDED;
        int safePage = Math.max(0, filters.page());
        int safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, filters.size()));
        long minLikes = Math.max(0, filters.minLikes());
        String normalizedQuery = filters.query() == null ? "" : filters.query().trim();
        if (normalizedQuery.length() > 120) {
            normalizedQuery = normalizedQuery.substring(0, 120);
        }

        List<ExternalModelProvider> targets = filters.source() != null
                ? List.of(requireProvider(filters.source()))
                : List.copyOf(providers.values());

        // Primeiro sabemos quais fontes de fato serão consultadas, para dividir a página entre elas.
        ExternalModelProvider.SearchOptions probe = new ExternalModelProvider.SearchOptions(
                normalizedQuery, effectiveLicenses, sort, filters.printableOnly(), filters.featuredOnly(), safePage, safeSize);
        List<ExternalModelProvider> active = targets.stream()
                .filter(ExternalModelProvider::isConfigured)
                .filter(p -> p.skipReason(probe) == null)
                .toList();
        int perProvider = active.size() <= 1 ? safeSize : (int) Math.ceil((double) safeSize / active.size());
        ExternalModelProvider.SearchOptions options = new ExternalModelProvider.SearchOptions(
                normalizedQuery, effectiveLicenses, sort, filters.printableOnly(), filters.featuredOnly(), safePage, perProvider);

        Map<ExternalModelProvider, CompletableFuture<SearchPage>> futures = new LinkedHashMap<>();
        for (ExternalModelProvider provider : active) {
            futures.put(provider, CompletableFuture.supplyAsync(() -> provider.search(options), EXECUTOR));
        }

        List<SourceStatus> statuses = new ArrayList<>();
        List<List<ExternalModelCandidate>> perSource = new ArrayList<>();
        int blockedTotal = 0;
        boolean hasMore = false;

        for (ExternalModelProvider provider : targets) {
            ExternalCatalogSource src = provider.source();
            if (!provider.isConfigured()) {
                statuses.add(new SourceStatus(src, src.getLabel(), SourceState.UNAVAILABLE,
                        provider.unavailableReason(), 0, 0, false));
                continue;
            }
            String skip = provider.skipReason(probe);
            if (skip != null) {
                statuses.add(new SourceStatus(src, src.getLabel(), SourceState.SKIPPED, skip, 0, 0, false));
                continue;
            }
            try {
                SearchPage result = futures.get(provider).join();
                List<ExternalModelCandidate> filtered = result.items().stream()
                        .filter(ExternalModelCandidate::isSafe)
                        .filter(c -> effectiveLicenses.contains(c.license()))
                        .filter(c -> effectiveFormats == null || c.formats().stream().anyMatch(effectiveFormats::contains))
                        .filter(c -> !filters.printableOnly() || c.printReady())
                        .filter(c -> !filters.featuredOnly() || c.metrics().featured())
                        .filter(c -> minLikes == 0 || (c.metrics().likes() != null && c.metrics().likes() >= minLikes))
                        .toList();
                perSource.add(filtered);
                blockedTotal += result.blockedCount();
                hasMore = hasMore || result.hasMore();
                statuses.add(new SourceStatus(src, src.getLabel(), SourceState.OK, null,
                        filtered.size(), result.blockedCount(), result.hasMore()));
            } catch (Exception ex) {
                Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                log.warn("Acervo: falha ao consultar {}: {}", src, cause.getMessage());
                statuses.add(new SourceStatus(src, src.getLabel(), SourceState.ERROR,
                        describeFailure(cause), 0, 0, false));
            }
        }

        List<ExternalModelCandidate> merged = sortMerged(interleave(perSource), sort);
        Map<String, String> imported = importedGuids(merged);
        List<AdminAcervoResponses.Item> items = merged.stream()
                .filter(c -> !filters.hideImported() || !imported.containsKey(c.key()))
                .map(c -> toItem(c, imported.get(c.key())))
                .toList();

        return new AdminAcervoResponses.SearchResult(items, statuses, safePage, safeSize, hasMore, blockedTotal);
    }

    /**
     * Cada fonte já devolve a página na ordem pedida; aqui reordenamos a mistura entre fontes.
     * Itens sem a métrica (ex.: NASA, sem curtidas) vão para o fim, preservando a ordem original.
     */
    static List<ExternalModelCandidate> sortMerged(List<ExternalModelCandidate> merged, AcervoSort sort) {
        Comparator<ExternalModelCandidate> comparator = switch (sort) {
            case RELEVANCE -> null;
            case RECOMMENDED -> Comparator.comparingDouble((ExternalModelCandidate c) -> c.metrics().recommendationScore()).reversed();
            case DOWNLOADS -> metric(c -> c.metrics().downloads());
            case LIKES -> metric(c -> c.metrics().likes());
            case MAKES -> metric(c -> c.metrics().makes());
            case NEWEST -> Comparator.comparing((ExternalModelCandidate c) -> c.metrics().publishedAt(),
                    Comparator.nullsLast(Comparator.reverseOrder()));
        };
        if (comparator == null) return merged;
        List<ExternalModelCandidate> sorted = new ArrayList<>(merged);
        sorted.sort(comparator); // sort estável: empates mantêm a intercalação entre fontes
        return sorted;
    }

    private static Comparator<ExternalModelCandidate> metric(java.util.function.Function<ExternalModelCandidate, Long> getter) {
        return Comparator.comparing(getter, Comparator.nullsLast(Comparator.reverseOrder()));
    }

    @Override
    public AdminAcervoResponses.Item getItem(ExternalCatalogSource source, String externalId) {
        ExternalModelProvider provider = requireProvider(source);
        if (!provider.isConfigured()) {
            throw new BadRequestException(provider.unavailableReason(), MessageCd.VALIDATION_ERROR);
        }
        ExternalModelCandidate candidate = provider.fetch(externalId)
                .orElseThrow(() -> new NotFoundException(MessageCd.GENERIC_404));
        if (!candidate.isSafe()) {
            throw new BadRequestException(
                    "Licença \"" + candidate.licenseRaw() + "\" não permite uso comercial — bloqueado automaticamente.",
                    MessageCd.VALIDATION_ERROR);
        }
        String guid = model3DRepository.findBySourceProviderAndSourceExternalId(source, candidate.externalId())
                .map(Model3D::getGuid)
                .orElse(null);
        return toItem(candidate, guid);
    }

    // ── Importação ───────────────────────────────────────────────────────────

    @Override
    public AdminAcervoResponses.ImportResult importItems(AdminAcervoImportRequest request) {
        User admin = ServiceContext.getUserOrThrow();
        String category = resolveCategory(request.category());

        List<ImportItemResult> results = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (AdminAcervoImportRequest.Item item : request.items()) {
            if (!seen.add(item.source().getCode() + ":" + item.externalId())) continue;
            results.add(importOne(admin, item.source(), item.externalId().trim(), category));
        }

        int imported = (int) results.stream().filter(r -> r.outcome() == ImportOutcome.IMPORTED).count();
        int skipped = (int) results.stream().filter(r -> r.outcome() == ImportOutcome.ALREADY_IMPORTED
                || r.outcome() == ImportOutcome.LICENSE_BLOCKED).count();
        int failed = results.size() - imported - skipped;
        return new AdminAcervoResponses.ImportResult(imported, skipped, failed, results, getStats());
    }

    private ImportItemResult importOne(User admin, ExternalCatalogSource source, String externalId, String category) {
        ExternalModelProvider provider = providers.get(source);
        if (provider == null || !provider.isConfigured()) {
            return new ImportItemResult(source, externalId, null, ImportOutcome.SOURCE_UNAVAILABLE,
                    provider != null ? provider.unavailableReason() : "Fonte desconhecida.", null, false);
        }

        Optional<Model3D> existing = model3DRepository.findBySourceProviderAndSourceExternalId(source, externalId);
        if (existing.isPresent()) {
            return new ImportItemResult(source, externalId, existing.get().getName(), ImportOutcome.ALREADY_IMPORTED,
                    "Este modelo já está no acervo.", existing.get().getGuid(), existing.get().getFileAssetId() != null);
        }

        ExternalModelCandidate candidate;
        try {
            // Reverificação no servidor: nunca confiamos na licença informada pelo cliente.
            candidate = provider.fetch(externalId).orElse(null);
        } catch (Exception ex) {
            log.warn("Acervo: falha ao reverificar {}:{} — {}", source, externalId, ex.getMessage());
            return new ImportItemResult(source, externalId, null, ImportOutcome.FAILED, describeFailure(ex), null, false);
        }
        if (candidate == null) {
            return new ImportItemResult(source, externalId, null, ImportOutcome.NOT_FOUND,
                    "Modelo não encontrado na fonte.", null, false);
        }
        if (!candidate.isSafe()) {
            return new ImportItemResult(source, externalId, candidate.name(), ImportOutcome.LICENSE_BLOCKED,
                    "Licença \"" + candidate.licenseRaw() + "\" bloqueada (somente CC0 e CC-BY).", null, false);
        }

        // Fontes que exigem credencial para baixar (Thingiverse): o backend baixa e guarda no storage do marketplace.
        FileAsset storedFile = null;
        String fileProblem = null;
        if (candidate.serverDownload()) {
            try {
                Optional<ExternalModelProvider.DownloadedFile> downloaded =
                        provider.download(candidate, properties.getMaxImportFileBytes());
                if (downloaded.isPresent()) {
                    ExternalModelProvider.DownloadedFile file = downloaded.get();
                    storedFile = fileAssetService.uploadBytes(file.content(), file.filename(), file.contentType(),
                            FileAsset.AssetType.MODEL);
                } else {
                    fileProblem = "a fonte não disponibilizou um arquivo STL/3MF/OBJ";
                }
            } catch (Exception ex) {
                log.warn("Acervo: falha ao baixar o arquivo de {}:{} — {}", source, externalId, ex.getMessage());
                fileProblem = "falha ao baixar o arquivo da fonte (" + describeFailure(ex) + ")";
            }
        }

        try {
            Model3D saved = persist(admin, candidate, category, storedFile, fileProblem);
            adminAuditService.record(
                    AuditAction.ACERVO_MODEL_IMPORTED,
                    TARGET_TYPE,
                    saved.getGuid(),
                    "Importado do " + source.getLabel() + " sob licença " + candidate.license().getCode(),
                    null,
                    auditSnapshot(saved)
            );
            boolean hasFile = saved.getFileAssetId() != null;
            String message;
            if (hasFile) {
                message = candidate.printableFileCount() > 1
                        ? "Importado e publicado com o arquivo principal (o projeto tem " + candidate.printableFileCount()
                          + " peças; as demais estão na fonte)."
                        : "Importado com arquivo e publicado no acervo.";
            } else if (fileProblem != null) {
                message = "Importado sem arquivo: " + fileProblem + ". Ficou em revisão para anexar o arquivo.";
            } else {
                message = "Importado sem arquivo (" + source.getLabel()
                        + " exige login do usuário para download) — ficou em revisão para anexar o arquivo.";
            }
            return new ImportItemResult(source, externalId, saved.getName(), ImportOutcome.IMPORTED,
                    message, saved.getGuid(), hasFile);
        } catch (DataIntegrityViolationException ex) {
            return new ImportItemResult(source, externalId, candidate.name(), ImportOutcome.ALREADY_IMPORTED,
                    "Este modelo já está no acervo.", null, false);
        } catch (Exception ex) {
            log.error("Acervo: falha ao importar {}:{}", source, externalId, ex);
            return new ImportItemResult(source, externalId, candidate.name(), ImportOutcome.FAILED,
                    "Erro ao salvar o modelo no acervo.", null, false);
        }
    }

    private Model3D persist(User admin, ExternalModelCandidate candidate, String category,
                            FileAsset storedFile, String fileProblem) {
        Instant now = Instant.now();
        FileAsset asset = storedFile;
        if (asset == null && candidate.downloadUrl() != null) {
            asset = new FileAsset();
            asset.setUserId(admin.getId());
            asset.setAssetUrl(truncate(candidate.downloadUrl(), 1000));
            asset.setName(truncate(Objects.requireNonNullElse(candidate.downloadFileName(), "modelo"), 255));
            asset.setAssetType(candidate.downloadUrl().toLowerCase(Locale.ROOT).endsWith(".zip")
                    ? FileAsset.AssetType.ARCHIVE_3D
                    : FileAsset.AssetType.MODEL);
            asset.setStatus(StatusCd.ACTIVE);
            asset = fileAssetRepository.save(asset);
        }

        String name = truncate(Objects.requireNonNullElse(candidate.name(), "Modelo " + candidate.externalId()), 150);
        String attribution = buildAttribution(candidate);
        List<String> tags = new ArrayList<>(candidate.tags() != null ? candidate.tags() : List.of());
        tags.add("acervo-livre");
        tags.add(candidate.license().getCode().toLowerCase(Locale.ROOT));

        Model3D model = new Model3D();
        model.setAuthorUserId(admin.getId());
        model.setFileAssetId(asset != null ? asset.getId() : null);
        model.setSlug(SlugUtil.ensureUniqueSlug(name, model3DRepository::existsBySlug));
        model.setName(name);
        model.setCategory(category != null ? category : defaultCategory(candidate.source()));
        model.setPrice(BigDecimal.ZERO);
        model.setDescription(composeDescription(candidate, attribution));
        model.setFormat(asset != null ? formatOf(asset.getName(), candidate.primaryFormat()) : candidate.primaryFormat());
        model.setLicense(LicenseType.CREATIVE_COMMONS);
        model.setFileSizeBytes(candidate.fileSizeBytes());
        model.setCustomizable(Boolean.FALSE);
        model.setCoverImageUrl(truncate(candidate.thumbnailUrl(), 1000));
        List<String> images = candidate.imageUrls() != null && !candidate.imageUrls().isEmpty()
                ? candidate.imageUrls()
                : (candidate.thumbnailUrl() != null ? List.of(candidate.thumbnailUrl()) : List.of());
        model.setImageUrlsJson(jsonCodec.toJsonArray(images));
        model.setTagsJson(jsonCodec.toJsonArray(tags.stream().distinct().limit(15).toList()));
        model.setStatus(StatusCd.ACTIVE);
        if (asset != null) {
            model.setModerationStatus(ModelModerationStatus.APPROVED);
            model.setModeratedByUserId(admin.getId());
            model.setModeratedAt(now);
        } else {
            model.setModerationStatus(ModelModerationStatus.PENDING_REVIEW);
            model.setModerationReason("Importado do acervo externo sem arquivo"
                    + (fileProblem != null ? " (" + fileProblem + ")" : "")
                    + ": anexe o arquivo baixado de " + candidate.sourceUrl() + " antes de aprovar.");
        }

        model.setSourceProvider(candidate.source());
        model.setSourceExternalId(candidate.externalId());
        model.setSourceUrl(truncate(candidate.sourceUrl(), 1000));
        model.setSourceAuthor(truncate(candidate.author(), 200));
        model.setSourceAuthorUrl(truncate(candidate.authorUrl(), 1000));
        model.setSourceLicense(candidate.license());
        model.setSourceLicenseRaw(truncate(candidate.licenseRaw(), 200));
        model.setAttributionText(attribution);
        model.setSourceImportedAt(now);
        model.setLicenseVerifiedAt(now);
        return model3DRepository.save(model);
    }

    // ── Sincronização (revalidação de licenças) ──────────────────────────────

    @Override
    public AdminAcervoResponses.SyncResult syncNow() {
        List<Model3D> batch = model3DRepository.findImportedForRevalidation(
                StatusCd.ACTIVE, PageRequest.of(0, Math.max(1, properties.getSyncBatchSize())));

        Map<Model3D, CompletableFuture<Optional<ExternalModelCandidate>>> checks = new LinkedHashMap<>();
        for (Model3D model : batch) {
            ExternalModelProvider provider = providers.get(model.getSourceProvider());
            if (provider == null || !provider.isConfigured()) {
                checks.put(model, CompletableFuture.completedFuture(null));
                continue;
            }
            checks.put(model, CompletableFuture.supplyAsync(() -> provider.fetch(model.getSourceExternalId()), EXECUTOR)
                    .exceptionally(ex -> null));
        }

        int valid = 0, revoked = 0, unreachable = 0;
        Instant now = Instant.now();
        for (Map.Entry<Model3D, CompletableFuture<Optional<ExternalModelCandidate>>> entry : checks.entrySet()) {
            Model3D model = entry.getKey();
            Optional<ExternalModelCandidate> fetched = entry.getValue().join();
            if (fetched == null || fetched.isEmpty()) {
                // Fonte fora do ar ou item removido: mantém o estado e tenta de novo na próxima sincronização.
                unreachable++;
                continue;
            }
            ExternalModelCandidate candidate = fetched.get();
            if (candidate.isSafe()) {
                valid++;
                model.setLicenseVerifiedAt(now);
                model.setSourceLicense(candidate.license());
                model.setSourceLicenseRaw(truncate(candidate.licenseRaw(), 200));
                model.setAttributionText(buildAttribution(candidate));
                model3DRepository.save(model);
            } else {
                revoked++;
                Map<String, Object> before = auditSnapshot(model);
                model.setLicenseVerifiedAt(now);
                model.setSourceLicenseRaw(truncate(candidate.licenseRaw(), 200));
                model.setModerationStatus(ModelModerationStatus.REJECTED);
                model.setModerationReason("Licença alterada na fonte para \"" + candidate.licenseRaw()
                        + "\" — retirado do acervo automaticamente (somente CC0 e CC-BY).");
                model.setModeratedAt(now);
                Model3D saved = model3DRepository.save(model);
                adminAuditService.record(AuditAction.ACERVO_LICENSE_REVOKED, TARGET_TYPE, saved.getGuid(),
                        saved.getModerationReason(), before, auditSnapshot(saved));
            }
        }

        adminAuditService.record(AuditAction.ACERVO_SYNCED, "ACERVO", null,
                "Revalidação de licenças do acervo importado",
                null,
                Map.of("checked", batch.size(), "valid", valid, "revoked", revoked, "unreachable", unreachable));

        return new AdminAcervoResponses.SyncResult(batch.size(), valid, revoked, unreachable, now, getStats());
    }

    @Override
    public AdminAcervoResponses.Stats getStats() {
        List<AdminAcervoResponses.SourceCount> bySource = new ArrayList<>();
        long total = 0;
        for (ExternalCatalogSource source : ExternalCatalogSource.values()) {
            long count = model3DRepository.countBySourceProviderAndStatus(source, StatusCd.ACTIVE);
            total += count;
            ExternalModelProvider provider = providers.get(source);
            boolean configured = provider != null && provider.isConfigured();
            bySource.add(new AdminAcervoResponses.SourceCount(source, source.getLabel(), count, configured,
                    configured ? null : (provider != null ? provider.unavailableReason() : "Fonte não registrada.")));
        }
        return new AdminAcervoResponses.Stats(total, bySource, model3DRepository.findLatestLicenseVerification());
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private ExternalModelProvider requireProvider(ExternalCatalogSource source) {
        ExternalModelProvider provider = providers.get(source);
        if (provider == null) {
            throw new NotFoundException(MessageCd.GENERIC_404);
        }
        return provider;
    }

    private Map<String, String> importedGuids(List<ExternalModelCandidate> candidates) {
        Map<ExternalCatalogSource, List<String>> idsBySource = candidates.stream()
                .collect(Collectors.groupingBy(ExternalModelCandidate::source,
                        () -> new EnumMap<>(ExternalCatalogSource.class),
                        Collectors.mapping(ExternalModelCandidate::externalId, Collectors.toList())));
        Map<String, String> result = new java.util.HashMap<>();
        idsBySource.forEach((source, ids) -> model3DRepository
                .findAllBySourceProviderAndSourceExternalIdIn(source, ids)
                .forEach(m -> result.put(source.getCode() + ":" + m.getSourceExternalId(), m.getGuid())));
        return result;
    }

    private AdminAcervoResponses.Item toItem(ExternalModelCandidate c, String importedGuid) {
        SafeLicense license = c.license();
        return new AdminAcervoResponses.Item(
                c.source(),
                c.source().getLabel(),
                c.externalId(),
                c.name(),
                c.author(),
                c.authorUrl(),
                c.sourceUrl(),
                c.thumbnailUrl(),
                c.imageUrls() != null ? c.imageUrls() : List.of(),
                truncate(c.description(), 4000),
                license,
                license.getLabel(),
                c.licenseRaw(),
                license.getDeedUrl(),
                c.formats().stream().map(FileFormat3D::getCode).toList(),
                c.primaryFormat().getCode(),
                c.fileSizeBytes(),
                c.hasFileForImport(),
                c.downloadUrl(),
                c.embedUrl(),
                c.tags() != null ? c.tags() : List.of(),
                license.requiresAttribution(),
                buildAttribution(c),
                importedGuid != null,
                importedGuid,
                c.metrics().likes(),
                c.metrics().downloads(),
                c.metrics().makes(),
                c.metrics().views(),
                c.metrics().publishedAt(),
                c.metrics().featured(),
                c.printReady(),
                c.printableFileCount()
        );
    }

    static String buildAttribution(ExternalModelCandidate c) {
        String author = Objects.requireNonNullElse(c.author(), "autor desconhecido");
        String title = Objects.requireNonNullElse(c.name(), "Modelo 3D");
        if (c.license() == SafeLicense.CC_BY) {
            return "\"" + title + "\" por " + author + " (" + c.source().getLabel() + "), disponível em "
                    + c.sourceUrl() + ". Licenciado sob Creative Commons Attribution (CC BY) — "
                    + SafeLicense.CC_BY.getDeedUrl() + ". Arquivo original sem endosso do autor.";
        }
        return "\"" + title + "\" — " + author + " (" + c.source().getLabel() + "), " + c.sourceUrl()
                + ". Domínio público (CC0); crédito mantido por boa prática.";
    }

    private static String composeDescription(ExternalModelCandidate c, String attribution) {
        StringBuilder sb = new StringBuilder();
        if (c.description() != null) {
            sb.append(truncate(c.description(), 6000)).append("\n\n");
        }
        sb.append("— Acervo livre importado de ").append(c.source().getLabel()).append(" —\n").append(attribution);
        return sb.toString();
    }

    private static String resolveCategory(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!MODEL_CATEGORIES.contains(normalized)) {
            throw new BadRequestException("Categoria inválida: " + raw, MessageCd.VALIDATION_ERROR);
        }
        return normalized;
    }

    private static String defaultCategory(ExternalCatalogSource source) {
        return switch (source) {
            case NASA, SMITHSONIAN -> "science";
            case THINGIVERSE, SKETCHFAB, MYMINIFACTORY -> "home";
        };
    }

    private static Map<String, Object> auditSnapshot(Model3D m) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", m.getName());
        snapshot.put("slug", m.getSlug());
        snapshot.put("moderationStatus", m.getModerationStatus() != null ? m.getModerationStatus().getCode() : null);
        snapshot.put("sourceProvider", m.getSourceProvider() != null ? m.getSourceProvider().getCode() : null);
        snapshot.put("sourceExternalId", m.getSourceExternalId());
        snapshot.put("sourceUrl", m.getSourceUrl());
        snapshot.put("sourceLicense", m.getSourceLicense() != null ? m.getSourceLicense().getCode() : null);
        snapshot.put("sourceLicenseRaw", m.getSourceLicenseRaw());
        snapshot.put("fileAttached", m.getFileAssetId() != null);
        return snapshot;
    }

    private static List<ExternalModelCandidate> interleave(List<List<ExternalModelCandidate>> lists) {
        List<ExternalModelCandidate> merged = new ArrayList<>();
        int max = lists.stream().mapToInt(List::size).max().orElse(0);
        for (int i = 0; i < max; i++) {
            for (List<ExternalModelCandidate> list : lists) {
                if (i < list.size()) merged.add(list.get(i));
            }
        }
        return merged;
    }

    private static String describeFailure(Throwable ex) {
        if (ex instanceof ExternalHttpClient.ExternalSourceException ese) {
            int code = ese.getStatus();
            if (code == 401 || code == 403) return "Credencial recusada pela fonte (HTTP " + code + "). Confira o token no .env.";
            if (code == 429) return "Limite de requisições da fonte atingido. Tente novamente em alguns minutos.";
            if (code > 0) return "A fonte respondeu com erro HTTP " + code + ".";
            return ese.getMessage();
        }
        if (ex instanceof RestClientResponseException rre) {
            int code = rre.getStatusCode().value();
            if (code == 401 || code == 403) return "Credencial recusada pela fonte (HTTP " + code + ").";
            if (code == 429) return "Limite de requisições da fonte atingido. Tente novamente em alguns minutos.";
            return "A fonte respondeu com erro HTTP " + code + ".";
        }
        return "Fonte indisponível no momento.";
    }

    private static FileFormat3D formatOf(String filename, FileFormat3D fallback) {
        if (filename == null) return fallback;
        String lower = filename.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".3mf")) return FileFormat3D.THREE_MF;
        if (lower.endsWith(".stl")) return FileFormat3D.STL;
        if (lower.endsWith(".obj")) return FileFormat3D.OBJ;
        if (lower.endsWith(".glb") || lower.endsWith(".gltf")) return FileFormat3D.GLB;
        return fallback;
    }

    private static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
