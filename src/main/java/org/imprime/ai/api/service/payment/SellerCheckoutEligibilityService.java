package org.imprime.ai.api.service.payment;

import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.config.CheckoutPolicyProperties;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.OrderStatus;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.repo.db.OrderRepository;
import org.imprime.ai.api.repo.db.OrderStatusRepository;
import org.imprime.ai.api.service.AdminOrderSlaHelper;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.SellerTier;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Travas antifraude do vendedor no checkout do carrinho: conta Stripe ativa, loja não pausada
 * (manual, férias ou atraso crítico de postagem) e limite de pedidos simultâneos para iniciantes.
 */
@Service
@RequiredArgsConstructor
public class SellerCheckoutEligibilityService {

    private final CheckoutPolicyProperties policy;
    private final OrderRepository orderRepository;
    private final OrderStatusRepository orderStatusRepository;
    private final AdminOrderSlaHelper slaHelper;

    public enum BlockReason {
        PAYMENTS_DISABLED,
        SALES_PAUSED,
        OPEN_ORDER_LIMIT_REACHED
    }

    public record SellerStatus(
            Company company,
            SellerTier tier,
            long deliveredOrders,
            long openOrders,
            boolean stripeReady,
            BlockReason blockReason
    ) {
        public boolean canSell() {
            return blockReason == null;
        }
    }

    /**
     * @param excludeOrderId pedido pendente que será reaproveitado (não conta no limite); {@code null} se nenhum.
     * @param requireStripe  {@code false} apenas no modo simulado de desenvolvimento (sem chave Stripe).
     */
    public SellerStatus evaluate(Company company, Long excludeOrderId, boolean requireStripe, Instant now) {
        boolean ready = StringUtils.hasText(company.getStripeAccountId())
                && Boolean.TRUE.equals(company.getStripeChargesEnabled())
                && Boolean.TRUE.equals(company.getStripePayoutsEnabled());
        return evaluatePaymentReadiness(company, excludeOrderId, !requireStripe || ready, now, ready);
    }

    public SellerStatus evaluatePaymentReadiness(Company company, Long excludeOrderId, boolean ready, Instant now) {
        return evaluatePaymentReadiness(company, excludeOrderId, ready, now, ready);
    }

    private SellerStatus evaluatePaymentReadiness(Company company, Long excludeOrderId, boolean ready, Instant now,
                                                   boolean stripeReady) {
        long delivered = orderRepository.countDeliveredOrdersWithoutDispute(company.getId());
        SellerTier tier = CheckoutPricingCalculator.classifySeller(delivered, policy.getVerifiedMinDeliveredOrders());
        long open = orderRepository.countOpenOrdersForVendor(
                company.getId(), now, excludeOrderId == null ? 0L : excludeOrderId);

        BlockReason reason = null;
        if (!ready) {
            reason = BlockReason.PAYMENTS_DISABLED;
        } else if (isSalesPaused(company, now)) {
            reason = BlockReason.SALES_PAUSED;
        } else if (tier == SellerTier.BEGINNER && open >= policy.getBeginnerMaxOpenOrders()) {
            reason = BlockReason.OPEN_ORDER_LIMIT_REACHED;
        }
        return new SellerStatus(company, tier, delivered, open, stripeReady, reason);
    }

    public void assertCanSell(SellerStatus status) {
        if (status.blockReason() == null) {
            return;
        }
        throw new BadRequestException(switch (status.blockReason()) {
            case PAYMENTS_DISABLED -> MessageCd.SELLER_PAYMENTS_DISABLED;
            case SALES_PAUSED -> MessageCd.SELLER_SALES_PAUSED;
            case OPEN_ORDER_LIMIT_REACHED -> MessageCd.SELLER_OPEN_ORDER_LIMIT_REACHED;
        });
    }

    boolean isSalesPaused(Company company, Instant now) {
        if (company.getSalesPausedAt() != null
                || Boolean.TRUE.equals(company.getVacationMode())
                || !StatusCd.ACTIVE.equals(company.getStatus())) {
            return true;
        }
        return policy.isAutoPauseOnCriticalSla() && !criticalSlaOrderCodes(company, now, true).isEmpty();
    }

    /** Códigos dos pedidos pagos com atraso CRÍTICO de postagem (pausam a loja quando a política está ativa). */
    public List<String> criticalSlaOrderCodes(Company company, Instant now) {
        if (!policy.isAutoPauseOnCriticalSla()) {
            return List.of();
        }
        return criticalSlaOrderCodes(company, now, false);
    }

    private List<String> criticalSlaOrderCodes(Company company, Instant now, boolean stopAtFirst) {
        List<String> codes = new ArrayList<>();
        for (Order order : orderRepository.findPaidOrdersAwaitingShipment(company.getId())) {
            Optional<OrderStatus> latest = orderStatusRepository.findLatestStatusByOrderId(order.getId());
            if (latest.isEmpty()) continue;
            AdminOrderSlaHelper.SlaEvaluation sla = slaHelper.evaluateSla(order, latest.get(), company, now);
            if (sla.delayed() && "CRITICAL".equals(sla.severity())) {
                codes.add(order.getOrderCode() != null ? order.getOrderCode() : String.valueOf(order.getId()));
                if (stopAtFirst) break;
            }
        }
        return codes;
    }
}
