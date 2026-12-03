package org.imprime.ai.api.repo.db;

import org.imprime.ai.api.model.MakerShippingCarrierConfig;
import org.imprime.ai.api.model.enums.StatusCd;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface MakerShippingCarrierConfigRepository extends JpaRepository<MakerShippingCarrierConfig, Long> {
    List<MakerShippingCarrierConfig> findAllByCompanyIdAndStatusOrderByCarrierCompanyIdAsc(Long companyId, StatusCd status);

    Optional<MakerShippingCarrierConfig> findByCompanyIdAndCarrierCompanyIdAndStatus(
            Long companyId,
            Integer carrierCompanyId,
            StatusCd status
    );
}
