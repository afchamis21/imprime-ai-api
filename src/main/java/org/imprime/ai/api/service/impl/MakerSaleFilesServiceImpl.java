package org.imprime.ai.api.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.model.FileAsset;
import org.imprime.ai.api.model.oci.ObjectStorageKey;
import org.imprime.ai.api.service.ObjectStorageService;
import java.time.Duration;
import java.util.stream.IntStream;
import org.imprime.ai.api.http.response.PageResponse;
import org.imprime.ai.api.http.response.maker.SaleFileResponse;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.enums.OrderStatusCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.repo.db.OrderRepository;
import org.imprime.ai.api.service.MakerCompanyResolver;
import org.imprime.ai.api.service.MakerOrderSupport;
import org.imprime.ai.api.service.MakerSaleFilesService;
import org.imprime.ai.api.util.PageUtils;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class MakerSaleFilesServiceImpl implements MakerSaleFilesService {
    private static final Duration THUMBNAIL_URL_TTL = Duration.ofHours(1);

    public static final Set<OrderStatusCd> CLOSED_SALE_STATUSES = EnumSet.of(
            OrderStatusCd.CONFIRMED,
            OrderStatusCd.IN_PRODUCTION,
            OrderStatusCd.IN_TRANSIT,
            OrderStatusCd.COMPLETED
    );

    private final MakerCompanyResolver makerCompanyResolver;
    private final OrderRepository orderRepository;
    private final MakerOrderSupport makerOrderSupport;
    private final ObjectStorageService objectStorageService;

    @Override
    public PageResponse<SaleFileResponse> listSaleFiles(String query, OrderStatusCd orderStatus, Pageable pageable) {
        Company company = makerCompanyResolver.requireActiveMakerCompany();
        List<Order> orders = orderRepository.findAllByVendorIdAndStatusOrderByCreateDtDesc(company.getId(), StatusCd.ACTIVE);
        if (orders == null || orders.isEmpty()) {
            return PageUtils.paginate(List.of(), pageable);
        }

        Map<Long, OrderStatusCd> statuses = makerOrderSupport.latestStatuses(
                orders.stream().map(Order::getId).filter(Objects::nonNull).toList());
        List<Order> closed = orders.stream()
                .filter(o -> CLOSED_SALE_STATUSES.contains(statuses.get(o.getId())))
                .filter(o -> orderStatus == null || orderStatus.equals(statuses.get(o.getId())))
                .toList();
        if (closed.isEmpty()) {
            return PageUtils.paginate(List.of(), pageable);
        }

        Map<Long, List<MakerOrderSupport.ResolvedOrderFile>> filesByOrder = makerOrderSupport.resolveFiles(closed);
        Map<Long, String> buyerNames = makerOrderSupport.buyerNames(closed);
        Map<Long, java.time.Instant> dueDates = makerOrderSupport.dueDates(closed, company);
        String normalizedQuery = query != null && !query.isBlank() ? query.trim().toLowerCase(Locale.ROOT) : null;

        List<SaleFileResponse> result = new ArrayList<>();
        List<MakerOrderSupport.ResolvedOrderFile> sources = new ArrayList<>();
        for (Order order : closed) {
            List<MakerOrderSupport.ResolvedOrderFile> files = filesByOrder.getOrDefault(order.getId(), List.of());
            for (MakerOrderSupport.ResolvedOrderFile file : files) {
                String fileName = file.asset().getName() != null ? file.asset().getName() : "modelo.stl";
                SaleFileResponse response = new SaleFileResponse(
                        file.asset().getGuid(),
                        fileName,
                        file.plateName() != null ? file.plateName() : fileName,
                        file.plateNumber(),
                        extensionOf(fileName),
                        file.material(),
                        file.colorHex(),
                        file.sourceType(),
                        order.getGuid(),
                        order.getOrderCode(),
                        statuses.get(order.getId()),
                        buyerNames.get(order.getId()),
                        order.getCreateDt(),
                        dueDates.get(order.getId()),
                        files.size(),
                        null
                );
                if (normalizedQuery == null || matches(response, normalizedQuery)) {
                    result.add(response);
                    sources.add(file);
                }
            }
        }
        // Assina URLs de miniatura só para os itens da página retornada.
        return PageUtils.paginate(IntStream.range(0, result.size()).boxed().toList(), pageable)
                .map(i -> withThumbnail(result.get(i), sources.get(i)));
    }

    private SaleFileResponse withThumbnail(SaleFileResponse r, MakerOrderSupport.ResolvedOrderFile file) {
        String url = file.imageUrl();
        if (file.thumbnailKey() != null && !file.thumbnailKey().isBlank()) {
            try {
                url = objectStorageService.createPresignedDownloadUrl(
                        ObjectStorageKey.of(file.thumbnailKey(), FileAsset.AssetType.IMAGE), THUMBNAIL_URL_TTL).url();
            } catch (RuntimeException e) {
                log.warn("Não foi possível gerar a miniatura do arquivo [{}] do pedido [{}]", r.fileGuid(), r.orderGuid());
            }
        }
        if (url == null) {
            return r;
        }
        return new SaleFileResponse(r.fileGuid(), r.fileName(), r.displayName(), r.plateNumber(), r.format(),
                r.material(), r.colorHex(), r.sourceType(), r.orderGuid(), r.orderCode(), r.orderStatus(),
                r.customerName(), r.saleDate(), r.dueAt(), r.orderFilesCount(), url);
    }

    private static boolean matches(SaleFileResponse r, String q) {
        return contains(r.fileName(), q) || contains(r.displayName(), q)
                || contains(r.orderCode(), q) || contains(r.customerName(), q);
    }

    private static boolean contains(String value, String q) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(q);
    }

    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 && dot < fileName.length() - 1
                ? fileName.substring(dot + 1).toUpperCase(Locale.ROOT)
                : "STL";
    }
}
