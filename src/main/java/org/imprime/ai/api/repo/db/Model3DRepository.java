package org.imprime.ai.api.repo.db;

import org.imprime.ai.api.model.Model3D;
import org.imprime.ai.api.model.enums.ExternalCatalogSource;
import org.imprime.ai.api.model.enums.StatusCd;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface Model3DRepository extends JpaRepository<Model3D, Long> {
    boolean existsBySlug(String slug);

    Optional<Model3D> findByGuid(String guid);

    Optional<Model3D> findByGuidAndStatus(String guid, StatusCd status);

    Optional<Model3D> findBySlugAndStatus(String slug, StatusCd status);

    List<Model3D> findAllByStatus(StatusCd status);

    List<Model3D> findAllByOrderByCreateDtDesc();

    long countByStatus(StatusCd status);

    List<Model3D> findAllByIdIn(Collection<Long> ids);

    List<Model3D> findAllByAuthorUserIdInAndStatusOrderByCreateDtDesc(Collection<Long> authorUserIds, StatusCd status);

    // ── Importador de Acervo 3D ──────────────────────────────────────────────
    Optional<Model3D> findBySourceProviderAndSourceExternalId(ExternalCatalogSource sourceProvider, String sourceExternalId);

    List<Model3D> findAllBySourceProviderAndSourceExternalIdIn(ExternalCatalogSource sourceProvider, Collection<String> sourceExternalIds);

    long countBySourceProviderIsNotNullAndStatus(StatusCd status);

    long countBySourceProviderAndStatus(ExternalCatalogSource sourceProvider, StatusCd status);

    @Query("select max(m.licenseVerifiedAt) from Model3D m where m.sourceProvider is not null")
    Instant findLatestLicenseVerification();

    @Query("select m from Model3D m where m.sourceProvider is not null and m.status = :status order by m.licenseVerifiedAt asc nulls first")
    List<Model3D> findImportedForRevalidation(@Param("status") StatusCd status, Pageable pageable);
}
