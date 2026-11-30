package org.imprime.ai.api.repo.db;

import org.imprime.ai.api.model.OrderFileAsset;
import org.imprime.ai.api.model.enums.StatusCd;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface OrderFileAssetRepository extends JpaRepository<OrderFileAsset, Long> {
    List<OrderFileAsset> findAllByOrderIdAndStatusOrderByPlateNumberAscIdAsc(Long orderId, StatusCd status);

    List<OrderFileAsset> findAllByOrderIdInAndStatusOrderByPlateNumberAscIdAsc(java.util.Collection<Long> orderIds, StatusCd status);

    Optional<OrderFileAsset> findFirstByOrderIdAndStatusAndThumbnailKeyIsNotNullOrderByPlateNumberAscIdAsc(
            Long orderId, StatusCd status);

    Optional<OrderFileAsset> findByIdAndOrderIdAndStatus(Long id, Long orderId, StatusCd status);
}
