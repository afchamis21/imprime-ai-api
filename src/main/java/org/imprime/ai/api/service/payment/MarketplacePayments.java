package org.imprime.ai.api.service.payment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.AsaasProperties;
import org.imprime.ai.api.http.response.CheckoutBreakdownResponse;
import org.imprime.ai.api.http.response.CheckoutSessionResponse;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.OrderShipmentStatus;
import org.imprime.ai.api.model.enums.OrderStatusCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.ConflictException;
import org.imprime.ai.api.model.exception.NotFoundException;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.OrderRepository;
import org.imprime.ai.api.repo.db.OrderShipmentRepository;
import org.imprime.ai.api.repo.db.OrderShippingQuoteRepository;
import org.imprime.ai.api.service.OrderStatusService;
import org.imprime.ai.api.validator.CnpjValidator;
import org.imprime.ai.api.validator.CpfValidator;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import static org.imprime.ai.api.service.payment.CheckoutPricingCalculator.*;
import static org.imprime.ai.api.service.payment.PaymentProvider.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class MarketplacePayments {
    private static final String PROVIDER = "ASAAS";
    private static final Duration HOLD = Duration.ofDays(7);
    private static final ZoneId BILLING_ZONE = ZoneId.of("America/Sao_Paulo");

    private final AsaasProperties configuration;
    private final PaymentProvider provider;
    private final SellerFinancialAccountService sellers;
    private final CompanyRepository companies;
    private final OrderRepository orders;
    private final OrderShipmentRepository shipments;
    private final OrderShippingQuoteRepository shippingQuotes;
    private final OrderStatusService statuses;
    private final TransactionTemplate transactions;

    public boolean enabled() {
        return configuration.isEnabled();
    }

    public boolean owns(Order order) {
        return PROVIDER.equals(order.getPaymentProvider());
    }

    public boolean sellerReady(Company seller) {
        return seller.getAsaasAccountId() != null && provider.sellerReady(sellers.account(seller));
    }

    public Breakdown pricing(long products, long shipping, PaymentMethod method, BigDecimal commission) {
        return AsaasPricingCalculator.calculate(products, shipping, method, commission, configuration.getPixFixedCents());
    }

    public void validateBuyer(User buyer) {
        buyerDocument(buyer);
    }

    public CheckoutSessionResponse prepare(Order order, Breakdown breakdown, boolean quote) {
        String reference = (quote ? "quote-" : "cart-") + UUID.randomUUID();
        order.setPaymentProvider(PROVIDER);
        order.setExternalPaymentId(null);
        order.setPaymentReference(reference);
        order.setCheckoutSessionId(reference);
        order.setStripeAccountId(null);
        order.setSellerNetAmountCents(breakdown.productsCents() - breakdown.platformCommissionCents());
        order.setPayoutStatus("HELD");
        order.setPayoutReleaseAt(Instant.now().plus(HOLD));
        order.setPaymentCreateStarted(false);
        order.setPaymentSettled(false);
        order.setPaymentBlocked(false);
        orders.save(order);

        return prepared(order, breakdown);
    }

    public CheckoutSessionResponse finalizeCheckout(CheckoutSessionResponse session, User buyer) {
        if (!"PREPARED".equals(session.status())) return session;
        String reference = session.sessionId();
        OrderData data = transactions.execute(tx -> {
            Order order = orders.findLockedByPaymentReference(reference)
                    .filter(o -> owns(o) && Objects.equals(o.getBuyerId(), buyer.getId()))
                    .orElseThrow(() -> new NotFoundException(MessageCd.ORDER_NOT_FOUND));
            if ("CANCELLED".equals(order.getPayoutStatus())) throw new ConflictException(MessageCd.CONFLICT);
            if (order.isPaymentCreateStarted()) return null;
            Company vendor = companies.findById(order.getVendorId()).orElseThrow();
            OrderData request = new OrderData(reference, (buyer.getFirstName() + " " + buyer.getLastName()).trim(),
                    buyer.getEmail(), buyerDocument(buyer), vendor.getAsaasWalletId(),
                    PaymentMethod.fromApiValue(order.getPaymentMethod()), session.breakdown().finalTotalCents(),
                    order.getSellerNetAmountCents(), LocalDate.now(BILLING_ZONE), order.getGuid());
            order.setPaymentCreateStarted(true);
            return request;
        });
        Payment payment;
        try {
            payment = data == null ? provider.findPayment(reference) : provider.createPayment(data);
        } catch (PaymentGatewayException ex) {
            if (data != null && ex.rejected()) {
                transactions.executeWithoutResult(tx -> orders.findLockedByPaymentReference(reference)
                        .filter(order -> order.getExternalPaymentId() == null)
                        .ifPresent(order -> order.setPaymentCreateStarted(false)));
            }
            throw ex;
        }
        if (payment == null) throw new PaymentGatewayException();
        transactions.executeWithoutResult(tx -> {
            Order order = orders.findLockedByPaymentReference(reference).orElseThrow();
            associate(order, payment);
        });
        Payment result = provider.getPayment(payment.id());
        return new CheckoutSessionResponse(reference, result.url(), "CREATED", session.totalAmount(), session.currency(),
                session.orderGuid(), session.paymentMethod(), session.breakdown(), result.pix());
    }

    private static CheckoutSessionResponse prepared(Order order, Breakdown breakdown) {
        return new CheckoutSessionResponse(order.getCheckoutSessionId(), null, "PREPARED",
                order.getOrderTotal(), "brl", order.getGuid(), breakdown.paymentMethod().apiValue(),
                CheckoutBreakdownResponse.of(breakdown));
    }

    public CheckoutSessionResponse reuse(Order order, Breakdown breakdown) {
        if (order.getExternalPaymentId() == null) return prepared(order, breakdown);
        Payment existing = retrieve(order);
        if (existing.state() != PaymentState.PENDING) return null;
        return response(order, breakdown, existing);
    }

    private static CheckoutSessionResponse response(Order order, Breakdown breakdown, Payment payment) {
        return new CheckoutSessionResponse(order.getCheckoutSessionId(), payment.url(), "CREATED",
                order.getOrderTotal(), "brl", order.getGuid(), breakdown.paymentMethod().apiValue(),
                CheckoutBreakdownResponse.of(breakdown), payment.pix());
    }

    private static String buyerDocument(User buyer) {
        String document = SellerFinancialAccountService.normalizeDocument(buyer.getDocument());
        if (!document.matches("[0-9]+") || (!CpfValidator.isValid(document) && !CnpjValidator.isValid(document))) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
        return document;
    }

    private Payment retrieve(Order order) {
        String id = order.getExternalPaymentId();
        Payment payment = id == null ? provider.findPayment(order.getPaymentReference()) : provider.getPayment(id);
        if (payment == null) throw new PaymentGatewayException();
        associate(order, payment);
        return id == null && payment.state() == PaymentState.PENDING ? provider.getPayment(payment.id()) : payment;
    }

    private void associate(Order order, Payment payment) {
        if (!Objects.equals(order.getPaymentReference(), payment.reference())
                || order.getOrderTotal().movePointRight(2).longValueExact() != payment.amountCents()
                || (order.getExternalPaymentId() != null && !Objects.equals(order.getExternalPaymentId(), payment.id()))) {
            throw new ConflictException(MessageCd.CONFLICT);
        }
        order.setExternalPaymentId(payment.id());
    }

    public void cancel(Order order) {
        if (order.isPaymentCreateStarted() && !"CANCELLED".equals(order.getPayoutStatus())) {
            Payment payment = retrieve(order);
            if (payment.state() != PaymentState.CANCELLED) {
                if (payment.state() != PaymentState.PENDING) throw new ConflictException(MessageCd.CONFLICT);
                provider.cancelPayment(payment.id());
            }
        }
        order.setPayoutStatus("CANCELLED");
    }

    public void refresh(Order order, Consumer<Order> confirm) {
        if ("CANCELLED".equals(order.getPayoutStatus())) return;
        applyState(order, retrieve(order).state(), confirm);
    }

    @Transactional
    public void handleWebhook(String token, String body, Consumer<Order> cartConfirmed, Consumer<Order> quoteConfirmed) {
        WebhookEvent event = provider.parseWebhookEvent(token, body);
        if (event.payment() != null) {
            Payment incoming = event.payment();
            if (incoming.reference().isBlank()) return;
            orders.findLockedByPaymentReference(incoming.reference()).filter(this::owns).ifPresent(order -> {
                associate(order, incoming);
                PaymentState state = retrieve(order).state();
                if (event.refundDenied() && "REFUND_PENDING".equals(order.getPayoutStatus())
                        && (state == PaymentState.CONFIRMED || state == PaymentState.RECEIVED)) {
                    order.setPayoutStatus("HELD");
                }
                applyState(order, state, incoming.reference().startsWith("quote-") ? quoteConfirmed : cartConfirmed);
            });
        }
        if (event.transfer() != null && event.transfer().reference().startsWith("payout-")) {
            orders.findLockedByGuid(event.transfer().reference().substring("payout-".length()))
                    .filter(this::owns).ifPresent(order -> {
                        Company company = companies.findById(order.getVendorId()).orElseThrow();
                        applyTransfer(order, provider.getTransfer(sellers.account(company), event.transfer().id()));
                    });
        }
    }

    private void applyState(Order order, PaymentState state, Consumer<Order> confirm) {
        if ("CANCELLED".equals(order.getPayoutStatus())) return;
        switch (state) {
            case CONFIRMED, RECEIVED -> {
                order.setPaymentBlocked(false);
                if (order.getPaymentConfirmedAt() == null) {
                    if (statuses.findLatest(order).getStatusCd() == OrderStatusCd.CANCELLED) {
                        order.setPaymentBlocked(true);
                        return;
                    }
                    confirm.accept(order);
                    order.setPayoutReleaseAt(order.getPaymentConfirmedAt().plus(HOLD));
                }
                if (state == PaymentState.RECEIVED) order.setPaymentSettled(true);
            }
            case REFUNDED -> markRefunded(order);
            case REFUND_PENDING, BLOCKED -> order.setPaymentBlocked(true);
            case CANCELLED -> {
                if (order.getPaymentConfirmedAt() == null) {
                    order.setPayoutStatus("CANCELLED");
                    order.setCheckoutExpiresAt(null);
                    if (order.getPaymentReference().startsWith("cart-")
                            && statuses.findLatest(order).getStatusCd() == OrderStatusCd.CREATED) {
                        statuses.move(order, OrderStatusCd.CANCELLED, false);
                        shippingQuotes.findAllByUsedOrderIdAndStatus(order.getId(), StatusCd.ACTIVE)
                                .forEach(quote -> quote.setUsedOrderId(null));
                    }
                }
            }
            case PENDING -> { }
        }
    }

    public String refund(String orderGuid) {
        String paymentId = transactions.execute(tx -> {
            Order order = orders.findLockedByGuid(orderGuid).filter(this::owns)
                    .orElseThrow(() -> new NotFoundException(MessageCd.ORDER_NOT_FOUND));
            if (!"HELD".equals(order.getPayoutStatus()) || order.getPaymentConfirmedAt() == null
                    || order.getExternalPaymentId() == null) {
                throw new ConflictException(MessageCd.CONFLICT);
            }
            order.setPayoutStatus("REFUND_PENDING");
            return order.getExternalPaymentId();
        });
        PaymentState state;
        try {
            state = provider.refundPayment(paymentId, null);
        } catch (PaymentGatewayException ex) {
            if (ex.rejected()) {
                transactions.executeWithoutResult(tx -> orders.findLockedByGuid(orderGuid)
                        .filter(order -> "REFUND_PENDING".equals(order.getPayoutStatus()))
                        .ifPresent(order -> order.setPayoutStatus("HELD")));
            }
            throw ex;
        }
        if (state == PaymentState.REFUNDED) {
            transactions.executeWithoutResult(tx -> orders.findLockedByGuid(orderGuid).ifPresent(this::markRefunded));
            return "REFUNDED";
        }
        return "REFUND_PENDING";
    }

    private void markRefunded(Order order) {
        order.setPaymentBlocked(true);
        if (!"PAID".equals(order.getPayoutStatus()) && !"PROCESSING".equals(order.getPayoutStatus())) {
            order.setPayoutStatus("CANCELLED");
        }
        OrderStatusCd current = statuses.findLatest(order).getStatusCd();
        if (statuses.canMoveTo(current, OrderStatusCd.REFUNDED)) {
            statuses.move(order, OrderStatusCd.REFUNDED);
        }
    }

    @Scheduled(fixedDelayString = "${imprime.ai.asaas.payout-poll-ms:120000}")
    public void releaseEligiblePayouts() {
        if (!enabled()) return;
        for (Long id : orders.findEligiblePayoutIds(PageRequest.of(0, 50))) {
            try {
                Payout payout = transactions.execute(tx -> claim(id));
                if (payout == null) continue;
                sendPayout(id, payout);
            } catch (RuntimeException ex) {
                log.warn("Repasse do pedido {} requer nova verificação ou conciliação ({})",
                        id, ex.getClass().getSimpleName());
            }
        }
    }

    @Scheduled(fixedDelayString = "${imprime.ai.asaas.payout-reconciliation-ms:600000}")
    public void reconcileProcessingPayouts() {
        if (!enabled()) return;
        for (Long id : orders.findProcessingPayoutIds(PageRequest.of(0, 50))) {
            try {
                transactions.executeWithoutResult(tx -> orders.findLockedById(id).ifPresent(order -> {
                    if (!"PROCESSING".equals(order.getPayoutStatus())) return;
                    Company seller = companies.findById(order.getVendorId()).orElseThrow();
                    applyTransfer(order, provider.getTransfer(sellers.account(seller), order.getExternalPayoutId()));
                }));
            } catch (RuntimeException ex) {
                log.warn("Conciliação do repasse do pedido {} pendente ({})", id, ex.getClass().getSimpleName());
            }
        }
    }

    private void sendPayout(Long id, Payout payout) {
        try {
            transactions.executeWithoutResult(tx -> orders.findLockedById(id).ifPresent(order -> {
                if (!"PROCESSING".equals(order.getPayoutStatus())) return;
                if (order.isPaymentBlocked() || orders.hasOpenPaymentClaim(id)) {
                    order.setPayoutStatus("HELD");
                    return;
                }
                Transfer transfer = provider.releaseSellerPayout(payout.account(), payout.amount(),
                        payout.pixKey(), payout.reference());
                applyTransfer(order, transfer);
            }));
        } catch (PaymentGatewayException ex) {
            if (ex.rejected()) {
                transactions.executeWithoutResult(tx -> orders.findLockedById(id)
                        .filter(order -> "PROCESSING".equals(order.getPayoutStatus()) && order.getExternalPayoutId() == null)
                        .ifPresent(order -> order.setPayoutStatus("FAILED")));
            }
            throw ex;
        }
    }

    private Payout claim(Long id) {
        Order order = orders.findLockedById(id).orElseThrow();
        if (!"HELD".equals(order.getPayoutStatus()) || !order.isPaymentSettled() || order.isPaymentBlocked()
                || !StatusCd.ACTIVE.equals(order.getStatus()) || order.getPayoutReleaseAt().isAfter(Instant.now())
                || statuses.findLatest(order).getStatusCd() != OrderStatusCd.COMPLETED
                || orders.hasOpenPaymentClaim(id)) return null;
        if (order.getShippingServiceId() != null) {
            var packages = shipments.findAllByOrderIdAndStatusOrderByPackageNumberAscIdAsc(id, StatusCd.ACTIVE);
            if (packages.isEmpty() || packages.stream().anyMatch(s -> s.getShipmentStatus() != OrderShipmentStatus.DELIVERED)) {
                return null;
            }
        }
        if (retrieve(order).state() != PaymentState.RECEIVED) return null;
        Company company = companies.findById(order.getVendorId()).orElseThrow();
        SellerSubaccount account = sellers.account(company);
        if (!provider.releasePaymentGuarantee(account, order.getExternalPaymentId(), order.getSellerNetAmountCents())) {
            return null;
        }
        order.setPayoutStatus("PROCESSING");
        return new Payout(account, sellers.pixKey(company), order.getSellerNetAmountCents(), payoutReference(order));
    }

    private void applyTransfer(Order order, Transfer transfer) {
        if (!"PROCESSING".equals(order.getPayoutStatus())) return;
        if (!payoutReference(order).equals(transfer.reference()) || transfer.amountCents() != order.getSellerNetAmountCents()
                || (order.getExternalPayoutId() != null && !order.getExternalPayoutId().equals(transfer.id()))) {
            throw new ConflictException(MessageCd.CONFLICT);
        }
        order.setExternalPayoutId(transfer.id());
        order.setPayoutStatus(transfer.state().name());
    }

    private static String payoutReference(Order order) {
        return "payout-" + order.getGuid();
    }

    private record Payout(SellerSubaccount account, String pixKey, long amount, String reference) {}
}
