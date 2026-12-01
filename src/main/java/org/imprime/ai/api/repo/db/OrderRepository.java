package org.imprime.ai.api.repo.db;

import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.enums.StatusCd;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface OrderRepository extends JpaRepository<Order, Long> {
    Optional<Order> findOrderByGuid(String orderGuid);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Order> findLockedByGuid(String orderGuid);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Order> findLockedById(Long orderId);

    Page<Order> findAllByBuyerIdAndStatus(Long buyerId, StatusCd status, Pageable pageable);

    Page<Order> findAllByVendorIdAndStatus(Long vendorId, StatusCd status, Pageable pageable);

    List<Order> findAllByBuyerIdAndStatusOrderByCreateDtDesc(Long buyerId, StatusCd status);

    List<Order> findAllByBuyerIdAndVendorIdAndStatusOrderByCreateDtDesc(Long buyerId, Long vendorId, StatusCd status);

    List<Order> findAllByVendorIdAndStatusOrderByCreateDtDesc(Long vendorId, StatusCd status);

    List<Order> findAllByStatusOrderByCreateDtDesc(StatusCd status);

    List<Order> findAllByCheckoutSessionIdAndBuyerIdAndStatusOrderByIdAsc(
            String checkoutSessionId,
            Long buyerId,
            StatusCd status
    );

    // ── Checkout do carrinho (Stripe Connect) ───────────────────────────────────────────────────────

    /** Checkouts do carrinho ainda não pagos e com sessão válida para o par comprador/vendedor. */
    String PENDING_CART_CHECKOUTS = """
            SELECT o FROM Order o
            WHERE o.buyerId = :buyerId AND o.vendorId = :vendorId AND o.status = :status
              AND o.paymentMethod IS NOT NULL AND o.paymentConfirmedAt IS NULL
              AND ((o.paymentProvider = 'ASAAS' AND o.paymentReference LIKE 'cart-%' AND o.payoutStatus = 'HELD')
                   OR (o.paymentProvider IS NULL AND o.checkoutExpiresAt > :now))
            ORDER BY o.id DESC
            """;

    @Query(PENDING_CART_CHECKOUTS)
    List<Order> findPendingCartCheckouts(
            @Param("buyerId") Long buyerId,
            @Param("vendorId") Long vendorId,
            @Param("status") StatusCd status,
            @Param("now") Instant now);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(PENDING_CART_CHECKOUTS)
    List<Order> findLockedPendingCartCheckouts(
            @Param("buyerId") Long buyerId,
            @Param("vendorId") Long vendorId,
            @Param("status") StatusCd status,
            @Param("now") Instant now);

    /** Pedidos entregues (Melhor Envio) sem disputa aberta e não cancelados/reembolsados. */
    @Query(value = """
            SELECT COUNT(DISTINCT o.order_id) FROM orders o
            JOIN order_shipment s ON s.order_id = o.order_id
                 AND s.shipment_status = 'DELIVERED' AND s.status = 'A'
            WHERE o.vendor_id = :vendorId AND o.status = 'A' AND o.payment_confirmed_at IS NOT NULL
              AND NOT EXISTS (SELECT 1 FROM support_ticket t
                              WHERE t.order_id = o.order_id AND t.is_dispute = TRUE AND t.status = 'A')
              AND COALESCE((SELECT os.status_cd FROM order_status os WHERE os.order_id = o.order_id
                            ORDER BY os.status_date DESC, os.order_status_id DESC LIMIT 1), '') NOT IN ('9.00', '9.02')
            """, nativeQuery = true)
    long countDeliveredOrdersWithoutDispute(@Param("vendorId") Long vendorId);

    /**
     * Pedidos em aberto do vendedor: pagos e ainda não concluídos/cancelados, mais checkouts do carrinho
     * aguardando pagamento com sessão ativa (reservam vaga para não estourar o limite de iniciantes).
     * {@code excludeOrderId} permite ignorar o próprio checkout reaproveitado (use 0 quando não houver).
     */
    @Query(value = """
            SELECT COUNT(*) FROM orders o
            WHERE o.vendor_id = :vendorId AND o.status = 'A' AND o.order_id <> :excludeOrderId
              AND (
                   (o.payment_method IS NOT NULL AND o.payment_confirmed_at IS NULL AND o.checkout_expires_at > :now)
                OR (o.payment_confirmed_at IS NOT NULL AND
                    (SELECT os.status_cd FROM order_status os WHERE os.order_id = o.order_id
                     ORDER BY os.status_date DESC, os.order_status_id DESC LIMIT 1)
                    IN ('2.00', '2.01', '2.015', '2.02'))
              )
            """, nativeQuery = true)
    long countOpenOrdersForVendor(
            @Param("vendorId") Long vendorId,
            @Param("now") Instant now,
            @Param("excludeOrderId") long excludeOrderId);

    /** Pedidos pagos ainda não postados (confirmado, em produção ou pronto para envio). */
    @Query(value = """
            SELECT o.* FROM orders o
            WHERE o.vendor_id = :vendorId AND o.status = 'A' AND o.payment_confirmed_at IS NOT NULL
              AND (SELECT os.status_cd FROM order_status os WHERE os.order_id = o.order_id
                   ORDER BY os.status_date DESC, os.order_status_id DESC LIMIT 1)
                  IN ('2.00', '2.01', '2.015')
            """, nativeQuery = true)
    List<Order> findPaidOrdersAwaitingShipment(@Param("vendorId") Long vendorId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.paymentReference = :reference")
    Optional<Order> findLockedByPaymentReference(@Param("reference") String reference);

    @Query(value = """
            SELECT o.order_id FROM orders o WHERE o.payment_provider = 'ASAAS' AND o.status = 'A'
              AND o.payout_status = 'HELD' AND o.payment_settled AND NOT o.payment_blocked
              AND o.payout_release_at <= CURRENT_TIMESTAMP
              AND (o.shipping_service_id IS NULL OR EXISTS (SELECT 1 FROM order_shipment s
                  WHERE s.order_id = o.order_id AND s.status = 'A' AND s.shipment_status = 'DELIVERED'))
              AND NOT EXISTS (SELECT 1 FROM support_ticket t WHERE t.order_id = o.order_id AND t.status = 'A'
                  AND t.is_dispute AND t.ticket_status NOT IN ('RESOLVED', 'CLOSED'))
              AND NOT EXISTS (SELECT 1 FROM refund_request r WHERE r.order_id = o.order_id AND r.status = 'A'
                  AND r.refund_status IN ('PENDING', 'APPROVED'))
              AND (SELECT os.status_cd FROM order_status os WHERE os.order_id = o.order_id
                   ORDER BY os.status_date DESC, os.order_status_id DESC LIMIT 1) = '3.00'
            ORDER BY o.payout_release_at, o.order_id
            """, nativeQuery = true)
    List<Long> findEligiblePayoutIds(Pageable page);

    @Query(value = """
            SELECT EXISTS(SELECT 1 FROM support_ticket t WHERE t.order_id = :orderId AND t.status = 'A'
                AND t.is_dispute AND t.ticket_status NOT IN ('RESOLVED', 'CLOSED'))
                OR EXISTS(SELECT 1 FROM refund_request r WHERE r.order_id = :orderId AND r.status = 'A'
                AND r.refund_status IN ('PENDING', 'APPROVED'))
            """, nativeQuery = true)
    boolean hasOpenPaymentClaim(@Param("orderId") Long orderId);

    @Query("""
            SELECT o.id FROM Order o WHERE o.paymentProvider = 'ASAAS' AND o.payoutStatus = 'PROCESSING'
                AND o.externalPayoutId IS NOT NULL
            ORDER BY o.updateDt, o.id
            """)
    List<Long> findProcessingPayoutIds(Pageable page);
}
