package org.imprime.ai.api.service.payment;

import com.stripe.exception.StripeException;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.CheckoutPolicyProperties;
import org.imprime.ai.api.config.StripeConfigProperties;
import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.request.payment.CheckoutItemRequest;
import org.imprime.ai.api.http.request.payment.CompleteCheckoutRequest;
import org.imprime.ai.api.http.request.payment.CreateCheckoutSessionRequest;
import org.imprime.ai.api.http.response.CheckoutBreakdownResponse;
import org.imprime.ai.api.http.response.CheckoutOptionsResponse;
import org.imprime.ai.api.http.response.CheckoutSessionResponse;
import org.imprime.ai.api.http.response.CompleteCheckoutResponse;
import org.imprime.ai.api.http.response.common.OrderSummaryResponse;
import org.imprime.ai.api.model.Address;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Model3D;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.OrderItem;
import org.imprime.ai.api.model.OrderShippingQuote;
import org.imprime.ai.api.model.Product;
import org.imprime.ai.api.model.PurchasedModel;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.EntityType;
import org.imprime.ai.api.model.enums.LicenseType;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.OrderStatusCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.BadGatewayException;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.ConflictException;
import org.imprime.ai.api.model.exception.ForbiddenException;
import org.imprime.ai.api.model.exception.NotFoundException;
import org.imprime.ai.api.notification.event.OrderPurchasedNotificationEvent;
import org.imprime.ai.api.repo.db.AddressRepository;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.Model3DRepository;
import org.imprime.ai.api.repo.db.OrderItemRepository;
import org.imprime.ai.api.repo.db.OrderRepository;
import org.imprime.ai.api.repo.db.OrderShippingQuoteRepository;
import org.imprime.ai.api.repo.db.OrderStatusRepository;
import org.imprime.ai.api.repo.db.ProductRepository;
import org.imprime.ai.api.repo.db.PurchasedModelRepository;
import org.imprime.ai.api.service.AddressService;
import org.imprime.ai.api.service.OrderStatusService;
import org.imprime.ai.api.service.OrderViewAssembler;
import org.imprime.ai.api.service.PaymentService;
import org.imprime.ai.api.service.PaymentService.ResolvedCartItem;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.Breakdown;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.PaymentMethod;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.PixEligibility;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.SellerTier;
import org.imprime.ai.api.service.payment.SellerCheckoutEligibilityService.SellerStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Checkout do carrinho com Stripe Connect — Direct Charges.
 *
 * <p>Fluxo: o pedido nasce como {@code CREATED} aguardando pagamento antes da sessão (para ancorar idempotência e
 * metadata); a confirmação acontece pelo webhook Connect ({@code checkout.session.completed} /
 * {@code async_payment_succeeded}) ou pela consulta do comprador ao voltar da Stripe — ambos idempotentes.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CartCheckoutService {

    static final String SIMULATED_PREFIX = "cs_test_sim_";
    private static final Duration REUSE_MIN_REMAINING = Duration.ofMinutes(2);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final StripeConfigProperties stripe;
    private final CheckoutPolicyProperties policy;
    private final StripeConnectGateway gateway;
    private final SellerCheckoutEligibilityService eligibility;
    private final PaymentService paymentService;
    private final AddressService addressService;
    private final AddressRepository addressRepository;
    private final CompanyRepository companyRepository;
    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final OrderStatusService orderStatusService;
    private final OrderStatusRepository orderStatusRepository;
    private final OrderViewAssembler orderViewAssembler;
    private final OrderShippingQuoteRepository shippingQuoteRepository;
    private final ProductRepository productRepository;
    private final PurchasedModelRepository purchasedModelRepository;
    private final Model3DRepository model3DRepository;
    @Autowired(required = false)
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private MarketplacePayments marketplacePayments;

    // ══════════════════════════════════════════════════════════════════════════════════════════════
    // Opções de pagamento (seletor do carrinho)
    // ══════════════════════════════════════════════════════════════════════════════════════════════

    @Transactional(readOnly = true)
    public CheckoutOptionsResponse options(CreateCheckoutSessionRequest request) {
        User buyer = ServiceContext.getUserOrThrow();
        Instant now = Instant.now();
        Prepared prepared = prepare(buyer, request, false, now);
        Long reusable = null; // em consulta, os checkouts pendentes do próprio comprador não ocupam vaga
        List<Order> pending = orderRepository.findPendingCartCheckouts(buyer.getId(), prepared.vendor().getId(),
                StatusCd.ACTIVE, now);
        if (!pending.isEmpty()) {
            reusable = pending.getFirst().getId();
        }
        SellerStatus seller = sellerStatus(prepared.vendor(), reusable, !canSimulate(), now);

        Breakdown pix = calculateOrThrow(prepared, PaymentMethod.PIX);
        Breakdown card = calculateOrThrow(prepared, PaymentMethod.CARD);
        PixEligibility pixEligibility = CheckoutPricingCalculator.pixEligibility(
                seller.tier(), pix.finalTotalCents(), policy.getBeginnerPixMaxCents());

        return new CheckoutOptionsResponse(
                prepared.vendor().getGuid(),
                prepared.vendor().getName(),
                seller.canSell(),
                seller.blockReason() == null ? null : seller.blockReason().name(),
                pixEligibility.eligible(),
                pixEligibility.reason() == null ? null : pixEligibility.reason().name(),
                seller.tier() == SellerTier.BEGINNER ? policy.getBeginnerPixMaxCents() : null,
                CheckoutBreakdownResponse.of(pix),
                CheckoutBreakdownResponse.of(card)
        );
    }

    // ══════════════════════════════════════════════════════════════════════════════════════════════
    // Criação da sessão
    // ══════════════════════════════════════════════════════════════════════════════════════════════

    @Transactional
    public CheckoutSessionResponse createSession(CreateCheckoutSessionRequest request) {
        User buyer = ServiceContext.getUserOrThrow();
        PaymentMethod method = parseMethod(request == null ? null : request.paymentMethod());
        Instant now = Instant.now();
        boolean asaas = marketplaceEnabled();
        boolean simulated = !asaas && canSimulate();
        if (asaas) marketplacePayments.validateBuyer(buyer);
        if (!asaas && !simulated && !gateway.isConfigured()) {
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }

        // Trava a linha do vendedor: serializa checkouts concorrentes (limite de pedidos em aberto).
        Prepared prepared = prepare(buyer, request, true, now);
        Company vendor = prepared.vendor();
        String fingerprint = fingerprint(prepared, method);

        List<Order> pending = pendingCartCheckouts(buyer, vendor.getId(), now, asaas);
        Order reusable = pending.stream()
                .filter(o -> (!asaas || marketplacePayments.owns(o)) && fingerprint.equals(o.getCheckoutFingerprint())
                        && o.getCheckoutSessionId() != null
                        && (asaas || (o.getCheckoutExpiresAt() != null
                        && o.getCheckoutExpiresAt().isAfter(now.plus(REUSE_MIN_REMAINING)))))
                .findFirst().orElse(null);

        // 1-3. Conta Stripe ativa, loja não pausada, limite de pedidos em aberto do iniciante.
        // O checkout pendente do próprio comprador (no máximo um por vendedor) será reaproveitado ou substituído,
        // então não ocupa vaga no limite.
        Long ownPendingId = pending.isEmpty() ? null : pending.getFirst().getId();
        SellerStatus seller = sellerStatus(vendor, ownPendingId, !simulated, now);
        eligibility.assertCanSell(seller);

        // Recálculo financeiro no servidor
        Breakdown breakdown = calculateOrThrow(prepared, method);

        // 4. Trava de Pix no servidor
        if (method == PaymentMethod.PIX) {
            PixEligibility pix = CheckoutPricingCalculator.pixEligibility(
                    seller.tier(), breakdown.finalTotalCents(), policy.getBeginnerPixMaxCents());
            if (!pix.eligible()) {
                throw new BadRequestException(MessageCd.PIX_NOT_ELIGIBLE);
            }
        }

        if (reusable != null && Objects.equals(reusable.getProcessingFeeCents(), breakdown.processingFeeCents())
                && Objects.equals(toCents(reusable.getOrderTotal()), breakdown.finalTotalCents())) {
            CheckoutSessionResponse existing = reuseOpenSession(reusable, breakdown, simulated);
            if (existing != null) {
                return existing;
            }
        }

        // Só um checkout ativo por comprador/vendedor: expira os demais e libera a cotação de frete.
        for (Order stale : pending) {
            cancelPendingCheckout(stale, "Substituído por um novo checkout", true);
        }

        Order order = createPendingOrder(buyer, prepared, breakdown, seller, fingerprint, now, request);
        if (asaas) return marketplacePayments.prepare(order, breakdown, false);

        if (simulated) {
            order.setCheckoutSessionId(SIMULATED_PREFIX + UUID.randomUUID().toString().replace("-", ""));
            orderRepository.save(order);
            return sessionResponse(order, null, "SIMULATED", breakdown);
        }

        SessionCreateParams params = buildSessionParams(order, prepared, breakdown, seller, buyer, request);
        try {
            Session session = gateway.createCheckoutSession(params, vendor.getStripeAccountId(),
                    "cart-checkout:" + order.getGuid() + ":" + method.apiValue());
            order.setCheckoutSessionId(session.getId());
            orderRepository.save(order);
            return sessionResponse(order, session.getUrl(), "CREATED", breakdown);
        } catch (StripeException ex) {
            log.error("Falha ao criar Checkout Session Connect para pedido [{}] na conta [{}]",
                    order.getGuid(), vendor.getStripeAccountId(), ex);
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
    }

    private CheckoutSessionResponse reuseOpenSession(Order order, Breakdown breakdown, boolean simulated) {
        if (marketplacePayments != null && marketplacePayments.owns(order)) {
            return marketplacePayments.reuse(order, breakdown);
        }
        if (simulated) {
            return sessionResponse(order, null, "SIMULATED", breakdown);
        }
        try {
            Session existing = gateway.retrieveCheckoutSession(order.getCheckoutSessionId(), order.getStripeAccountId());
            if ("open".equals(existing.getStatus())
                    && Objects.equals(existing.getAmountTotal(), breakdown.finalTotalCents())) {
                return sessionResponse(order, existing.getUrl(), "CREATED", breakdown);
            }
        } catch (StripeException ex) {
            log.warn("Não foi possível reaproveitar a sessão [{}]; criando nova.", order.getCheckoutSessionId(), ex);
        }
        return null;
    }

    SessionCreateParams buildSessionParams(Order order, Prepared prepared, Breakdown b, SellerStatus seller,
                                           User buyer, CreateCheckoutSessionRequest request) {
        String currency = stripe.getCurrency();
        Map<String, String> metadata = Map.of(
                "orderId", order.getGuid(),
                "sellerId", prepared.vendor().getGuid(),
                "paymentMethod", b.paymentMethod().apiValue(),
                "productsCents", Long.toString(b.productsCents()),
                "shippingCents", Long.toString(b.shippingCents()),
                "processingFeeCents", Long.toString(b.processingFeeCents()),
                "platformFeeCents", Long.toString(b.platformCommissionCents()),
                "sellerTier", seller.tier().name(),
                "buyerId", buyer.getGuid()
        );

        SessionCreateParams.PaymentMethodType methodType = b.paymentMethod() == PaymentMethod.PIX
                ? SessionCreateParams.PaymentMethodType.PIX
                : SessionCreateParams.PaymentMethodType.CARD;

        String customerEmail = request != null && StringUtils.hasText(request.customerEmail())
                ? request.customerEmail().trim() : buyer.getEmail();

        SessionCreateParams.Builder builder = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setCurrency(currency)
                .addPaymentMethodType(methodType)
                .setClientReferenceId(order.getGuid())
                .setLocale(SessionCreateParams.Locale.PT_BR)
                .setSuccessUrl(stripe.getSuccessUrl())
                .setCancelUrl(stripe.getCancelUrl())
                .setExpiresAt(order.getCheckoutExpiresAt().getEpochSecond())
                .putAllMetadata(metadata)
                .setPaymentIntentData(SessionCreateParams.PaymentIntentData.builder()
                        .setApplicationFeeAmount(b.applicationFeeCents())
                        .putAllMetadata(metadata)
                        .setDescription("Pedido " + order.getOrderCode())
                        .build());
        if (StringUtils.hasText(customerEmail)) {
            builder.setCustomerEmail(customerEmail);
        }
        if (b.paymentMethod() == PaymentMethod.PIX) {
            long ttlSeconds = Math.max(60, Duration.between(Instant.now(), order.getCheckoutExpiresAt()).getSeconds());
            builder.setPaymentMethodOptions(SessionCreateParams.PaymentMethodOptions.builder()
                    .setPix(SessionCreateParams.PaymentMethodOptions.Pix.builder()
                            .setExpiresAfterSeconds(ttlSeconds)
                            .build())
                    .build());
        }

        long lineSum = 0;
        for (ResolvedCartItem item : prepared.items()) {
            long unitCents = toCents(item.unitPrice());
            lineSum += unitCents * item.quantity();
            builder.addLineItem(lineItem(currency, item.itemName(),
                    "Maker: " + prepared.vendor().getName(), unitCents, item.quantity()));
        }
        if (b.shippingCents() > 0) {
            lineSum += b.shippingCents();
            builder.addLineItem(lineItem(currency, shippingLabel(prepared.quote()), null, b.shippingCents(), 1));
        }
        if (b.processingFeeCents() > 0) {
            lineSum += b.processingFeeCents();
            builder.addLineItem(lineItem(currency,
                    b.paymentMethod() == PaymentMethod.PIX
                            ? "Taxa de processamento (Pix)" : "Taxa de processamento (Cartão)",
                    null, b.processingFeeCents(), 1));
        }
        if (lineSum != b.finalTotalCents()) {
            // Nunca deveria acontecer: productsCents vem da mesma soma dos itens.
            log.error("Soma dos line_items ({}) diverge do total ({}) no pedido [{}]", lineSum, b.finalTotalCents(),
                    order.getGuid());
            throw new ConflictException(MessageCd.CONFLICT);
        }
        return builder.build();
    }

    private static SessionCreateParams.LineItem lineItem(String currency, String name, String description,
                                                         long unitCents, long quantity) {
        SessionCreateParams.LineItem.PriceData.ProductData.Builder product =
                SessionCreateParams.LineItem.PriceData.ProductData.builder().setName(name);
        if (StringUtils.hasText(description)) {
            product.setDescription(description);
        }
        return SessionCreateParams.LineItem.builder()
                .setQuantity(quantity)
                .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                        .setCurrency(currency)
                        .setUnitAmount(unitCents)
                        .setProductData(product.build())
                        .build())
                .build();
    }

    // ══════════════════════════════════════════════════════════════════════════════════════════════
    // Confirmação (retorno do comprador) e webhook Connect
    // ══════════════════════════════════════════════════════════════════════════════════════════════

    /**
     * Consulta/confirma o checkout ao voltar da Stripe. Retorna {@code null} quando a sessão não pertence ao fluxo
     * de checkout do carrinho (o controller então usa o fluxo legado, apenas sem Stripe configurada).
     */
    @Transactional
    public CompleteCheckoutResponse complete(CompleteCheckoutRequest request) {
        User buyer = ServiceContext.getUserOrThrow();
        if (request == null || !StringUtils.hasText(request.sessionId())) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
        String sessionId = request.sessionId().trim();
        List<Order> orders = orderRepository.findAllByCheckoutSessionIdAndBuyerIdAndStatusOrderByIdAsc(
                sessionId, buyer.getId(), StatusCd.ACTIVE);
        if (orders.isEmpty() || orders.stream().anyMatch(o -> o.getPaymentMethod() == null)) {
            return null;
        }

        Order order = orderRepository.findLockedById(orders.getFirst().getId())
                .orElseThrow(() -> new NotFoundException(MessageCd.ORDER_NOT_FOUND));
        boolean alreadyProcessed = order.getPaymentConfirmedAt() != null;

        if (!alreadyProcessed) {
            if (marketplacePayments != null && marketplacePayments.owns(order)) {
                marketplacePayments.refresh(order, this::markPaid);
            } else if (sessionId.startsWith(SIMULATED_PREFIX)) {
                if (!canSimulate()) throw new ForbiddenException();
                markPaid(order);
            } else {
                try {
                    Session session = gateway.retrieveCheckoutSession(sessionId, order.getStripeAccountId());
                    applySessionState(order, session, order.getStripeAccountId());
                } catch (StripeException ex) {
                    throw new BadGatewayException(MessageCd.BAD_GATEWAY);
                }
            }
        }

        OrderSummaryResponse summary = orderViewAssembler.toSummaryResponse(order);
        String status = order.getPaymentConfirmedAt() != null ? "PAID"
                : order.getCheckoutExpiresAt() == null ? "CANCELLED" : "PENDING";
        return new CompleteCheckoutResponse(sessionId, List.of(summary),
                summary.totalAmount() != null ? summary.totalAmount() : order.getOrderTotal(),
                stripe.getCurrency(), alreadyProcessed, status);
    }

    /** Processa um evento já autenticado (assinatura verificada) do endpoint de webhook Connect. */
    @Transactional
    public void handleConnectSessionEvent(String eventType, Session session, String connectedAccountId) {
        Map<String, String> metadata = session.getMetadata();
        String orderGuid = metadata == null ? null : metadata.get("orderId");
        if (!StringUtils.hasText(orderGuid)) {
            return; // sessão que não é do checkout do carrinho
        }
        Order order = orderRepository.findLockedByGuid(orderGuid).orElse(null);
        if (order == null || order.getPaymentMethod() == null) {
            log.warn("Webhook Connect [{}] para pedido desconhecido [{}]", eventType, orderGuid);
            return;
        }
        switch (eventType) {
            case "checkout.session.completed", "checkout.session.async_payment_succeeded" ->
                    applySessionState(order, session, connectedAccountId);
            case "checkout.session.async_payment_failed" -> {
                requireSameSession(order, session, connectedAccountId);
                cancelPendingCheckout(order, "Pagamento Pix não concluído", false);
            }
            case "checkout.session.expired" -> {
                requireSameSession(order, session, connectedAccountId);
                cancelPendingCheckout(order, "Sessão de pagamento expirada", false);
            }
            default -> {
            }
        }
    }

    private void applySessionState(Order order, Session session, String connectedAccountId) {
        requireSameSession(order, session, connectedAccountId);
        if (!"paid".equals(session.getPaymentStatus())) {
            return; // Pix gerado mas ainda não compensado: aguarda async_payment_succeeded
        }
        if (!stripe.getCurrency().equalsIgnoreCase(session.getCurrency())
                || !Objects.equals(toCents(order.getOrderTotal()), session.getAmountTotal())) {
            log.error("Sessão paga [{}] diverge do pedido [{}] (valor/moeda)", session.getId(), order.getGuid());
            throw new ConflictException(MessageCd.CONFLICT);
        }
        if (order.getPaymentConfirmedAt() != null) {
            return;
        }
        if (order.getCheckoutExpiresAt() == null) {
            // Pedido já cancelado localmente (substituído/expirado) mas a Stripe confirmou o pagamento.
            log.error("ATENÇÃO: pagamento confirmado para pedido cancelado [{}] sessão [{}] — requer reembolso manual",
                    order.getGuid(), session.getId());
            return;
        }
        markPaid(order);
    }

    private void requireSameSession(Order order, Session session, String connectedAccountId) {
        if (!Objects.equals(order.getCheckoutSessionId(), session.getId())
                || !Objects.equals(order.getGuid(), session.getClientReferenceId())
                || !Objects.equals(order.getStripeAccountId(), connectedAccountId)) {
            log.error("Sessão [{}] / conta [{}] não correspondem ao pedido [{}]", session.getId(), connectedAccountId,
                    order.getGuid());
            throw new ConflictException(MessageCd.CONFLICT);
        }
    }

    public void markPaid(Order order) {
        if (order.getPaymentConfirmedAt() != null) return;
        order.setPaymentConfirmedAt(Instant.now());
        orderRepository.save(order);

        boolean allDigital = true;
        for (OrderItem item : orderItemRepository.findAllByOrderIdAndStatusOrderByIdAsc(order.getId(), StatusCd.ACTIVE)) {
            if (item.getProductId() != null) {
                allDigital = false;
                productRepository.findById(item.getProductId()).ifPresent(product -> {
                    int current = product.getSalesCount() != null ? product.getSalesCount() : 0;
                    product.setSalesCount(current + item.getQuantity());
                    productRepository.save(product);
                });
            } else if (item.getModel3dId() != null) {
                grantPurchasedModel(order, item);
            }
        }

        orderStatusService.move(order, OrderStatusCd.CONFIRMED);
        if (allDigital) {
            orderStatusService.move(order, OrderStatusCd.COMPLETED);
        }
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new OrderPurchasedNotificationEvent(order.getId(), order.getGuid(), allDigital, false));
        }
    }

    private void grantPurchasedModel(Order order, OrderItem item) {
        if (purchasedModelRepository.existsByBuyerUserIdAndModel3dIdAndStatus(
                order.getBuyerId(), item.getModel3dId(), StatusCd.ACTIVE)) {
            return;
        }
        PurchasedModel purchase = new PurchasedModel();
        purchase.setBuyerUserId(order.getBuyerId());
        purchase.setModel3dId(item.getModel3dId());
        purchase.setOrderId(order.getId());
        purchase.setPricePaid(item.getUnitPrice());
        purchase.setLicense(model3DRepository.findById(item.getModel3dId())
                .map(Model3D::getLicense)
                .filter(Objects::nonNull)
                .orElse(LicenseType.PERSONAL));
        purchase.setDownloadsCount(0);
        purchase.setPurchasedAt(Instant.now());
        purchasedModelRepository.save(purchase);
    }

    void cancelPendingCheckout(Order order, String reason, boolean expireRemoteSession) {
        if (order.getPaymentConfirmedAt() != null || (order.getCheckoutExpiresAt() == null
                && (marketplacePayments == null || !marketplacePayments.owns(order)))) {
            return;
        }
        if (expireRemoteSession && marketplacePayments != null && marketplacePayments.owns(order)) {
            marketplacePayments.cancel(order);
        } else if (expireRemoteSession && order.getCheckoutSessionId() != null
                && !order.getCheckoutSessionId().startsWith(SIMULATED_PREFIX) && gateway.isConfigured()) {
            try {
                Session session = gateway.expireCheckoutSession(order.getCheckoutSessionId(), order.getStripeAccountId());
                if ("complete".equals(session.getStatus())) {
                    // Pago enquanto o comprador abria outro checkout: o webhook vai confirmar este pedido.
                    throw new ConflictException(MessageCd.CONFLICT);
                }
            } catch (StripeException ex) {
                log.warn("Falha ao expirar sessão [{}] do pedido [{}]", order.getCheckoutSessionId(), order.getGuid(), ex);
                throw new BadGatewayException(MessageCd.BAD_GATEWAY);
            }
        }
        order.setCheckoutExpiresAt(null);
        order.setCancellationReason(reason);
        orderRepository.save(order);
        orderStatusService.move(order, OrderStatusCd.CANCELLED, false);
        for (OrderShippingQuote quote : shippingQuoteRepository.findAllByUsedOrderIdAndStatus(order.getId(), StatusCd.ACTIVE)) {
            quote.setUsedOrderId(null);
            shippingQuoteRepository.save(quote);
        }
    }

    // ══════════════════════════════════════════════════════════════════════════════════════════════
    // Preparação, persistência e utilitários
    // ══════════════════════════════════════════════════════════════════════════════════════════════

    record Prepared(
            Company vendor,
            List<ResolvedCartItem> items,
            Address deliveryAddress,
            OrderShippingQuote quote,
            long productsCents,
            long shippingCents
    ) {
    }

    Prepared prepare(User buyer, CreateCheckoutSessionRequest request, boolean lockVendor, Instant now) {
        if (request == null || request.items() == null || request.items().isEmpty() || request.items().size() > 100) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }

        // Preços sempre do banco; nunca do frontend.
        List<ResolvedCartItem> items = new ArrayList<>(request.items().size());
        for (CheckoutItemRequest raw : request.items()) {
            items.add(paymentService.resolveCatalogItemStrict(raw));
        }

        // Direct Charges: exatamente um vendedor por checkout.
        Long vendorId = items.getFirst().vendorCompanyId();
        if (items.stream().anyMatch(i -> !Objects.equals(i.vendorCompanyId(), vendorId))) {
            throw new BadRequestException(MessageCd.CHECKOUT_SINGLE_SELLER_REQUIRED);
        }
        Company vendor = (lockVendor ? companyRepository.findForUpdateById(vendorId) : companyRepository.findById(vendorId))
                .orElseThrow(() -> new BadRequestException(MessageCd.CHECKOUT_ITEM_UNAVAILABLE));
        // Antifraude: o maker não compra da própria loja (evita inflar "pedidos entregues" e virar verificado).
        if (Objects.equals(vendor.getOwnerId(), buyer.getId()) || Objects.equals(buyer.getCompanyId(), vendor.getId())) {
            throw new BadRequestException(MessageCd.CHECKOUT_OWN_STORE);
        }

        Address address = resolveBuyerAddress(buyer, request.addressGuid());
        boolean hasPhysical = items.stream().anyMatch(i -> !i.digitalModel());

        OrderShippingQuote quote = null;
        long shippingCents = 0;
        if (hasPhysical) {
            List<String> guids = request.shippingQuoteGuids() == null ? List.of()
                    : request.shippingQuoteGuids().stream().filter(StringUtils::hasText).map(String::trim).distinct().toList();
            if (guids.size() != 1) {
                throw new BadRequestException(MessageCd.SHIPPING_QUOTE_INVALID);
            }
            quote = shippingQuoteRepository.findByGuidAndBuyerIdAndVendorIdAndDeliveryAddressIdAndStatusAndExpiresAtAfter(
                            guids.getFirst(), buyer.getId(), vendorId, address.getId(), StatusCd.ACTIVE, now)
                    .orElseThrow(() -> new BadRequestException(MessageCd.SHIPPING_QUOTE_INVALID));
            if (quote.getUsedOrderId() != null && !isOwnPendingCheckout(quote.getUsedOrderId(), buyer, vendorId, now, lockVendor && marketplaceEnabled())) {
                throw new BadRequestException(MessageCd.SHIPPING_QUOTE_INVALID);
            }
            shippingCents = toCents(quote.getQuotePrice());
            if (shippingCents <= 0) {
                throw new BadRequestException(MessageCd.SHIPPING_QUOTE_INVALID);
            }
        }

        long productsCents = 0;
        for (ResolvedCartItem item : items) {
            productsCents = Math.addExact(productsCents, Math.multiplyExact(toCents(item.unitPrice()), item.quantity()));
        }
        return new Prepared(vendor, List.copyOf(items), address, quote, productsCents, shippingCents);
    }

    private boolean isOwnPendingCheckout(Long orderId, User buyer, Long vendorId, Instant now, boolean locked) {
        return pendingCartCheckouts(buyer, vendorId, now, locked).stream()
                .anyMatch(o -> Objects.equals(o.getId(), orderId));
    }

    private List<Order> pendingCartCheckouts(User buyer, Long vendorId, Instant now, boolean locked) {
        return locked
                ? orderRepository.findLockedPendingCartCheckouts(buyer.getId(), vendorId, StatusCd.ACTIVE, now)
                : orderRepository.findPendingCartCheckouts(buyer.getId(), vendorId, StatusCd.ACTIVE, now);
    }

    private Address resolveBuyerAddress(User buyer, String addressGuid) {
        if (StringUtils.hasText(addressGuid)) {
            Address address = addressService.findByGuid(addressGuid.trim())
                    .orElseThrow(() -> new BadRequestException(MessageCd.INVALID_ADDRESS_GUID));
            if (!EntityType.USER.equals(address.getOwnerType()) || !Objects.equals(address.getOwnerId(), buyer.getId())) {
                throw new ForbiddenException();
            }
            if (!StatusCd.ACTIVE.equals(address.getStatus())) {
                throw new BadRequestException(MessageCd.INVALID_ADDRESS_GUID);
            }
            return address;
        }
        List<Address> addresses = addressService.findAllForUser(buyer);
        return addresses.stream().filter(a -> Boolean.TRUE.equals(a.getDefaultAddress())).findFirst()
                .or(() -> addresses.stream().findFirst())
                .orElseThrow(() -> new BadRequestException(MessageCd.MISSING_USER_ADDRESS));
    }

    private Order createPendingOrder(User buyer, Prepared prepared, Breakdown b, SellerStatus seller,
                                     String fingerprint, Instant now, CreateCheckoutSessionRequest request) {
        Company vendor = prepared.vendor();
        Long fromAddressId = addressRepository
                .findAllByOwnerTypeAndOwnerIdAndStatus(EntityType.COMPANY, vendor.getId(), StatusCd.ACTIVE)
                .stream().findFirst().map(Address::getId).orElse(null);

        String guid = UUID.randomUUID().toString();
        Order order = new Order();
        order.setGuid(guid);
        order.setOrderCode(orderViewAssembler.formatOrderCode(guid));
        order.setBuyerId(buyer.getId());
        order.setVendorId(vendor.getId());
        order.setFromAddressId(fromAddressId);
        order.setToAddressId(prepared.deliveryAddress().getId());
        order.setServiceAmount(fromCents(b.productsCents()));
        order.setShippingCost(fromCents(b.shippingCents()));
        order.setOrderTotal(fromCents(b.finalTotalCents()));
        order.setNotes(truncate(request.notes(), 2000));
        OrderShippingQuote quote = prepared.quote();
        if (quote != null) {
            order.setShippingServiceId(quote.getServiceId());
            order.setShippingServiceName(quote.getServiceName());
            order.setShippingQuotePrice(quote.getQuotePrice());
            order.setShippingDeliveryDays(quote.getDeliveryDays());
            order.setShippingQuoteSnapshotJson(quote.getSnapshotJson());
            order.setCarrierName(quote.getCarrierName());
        }
        order.setPaymentMethod(b.paymentMethod().apiValue());
        order.setProductsCents(b.productsCents());
        order.setShippingCents(b.shippingCents());
        order.setProcessingFeeCents(b.processingFeeCents());
        order.setPlatformFeeCents(b.platformCommissionCents());
        order.setApplicationFeeCents(b.applicationFeeCents());
        order.setSellerTier(seller.tier().name());
        order.setStripeAccountId(vendor.getStripeAccountId());
        order.setCheckoutFingerprint(fingerprint);
        order.setCheckoutExpiresAt(now.plus(Duration.ofMinutes(Math.max(30, policy.getSessionTtlMinutes()))));

        Order saved = orderRepository.save(order);
        for (ResolvedCartItem resolved : prepared.items()) {
            OrderItem item = new OrderItem();
            item.setOrderId(saved.getId());
            item.setProductId(resolved.product() != null ? resolved.product().getId() : null);
            item.setModel3dId(resolved.model() != null ? resolved.model().getId() : null);
            item.setItemName(resolved.itemName());
            item.setMaterial(resolved.material());
            item.setColorName(resolved.colorName());
            item.setQuantity(resolved.quantity());
            item.setUnitPrice(resolved.unitPrice());
            item.setLineTotal(resolved.lineTotal());
            orderItemRepository.save(item);
        }
        if (quote != null) {
            quote.setUsedOrderId(saved.getId());
            shippingQuoteRepository.save(quote);
        }
        orderStatusService.move(saved, OrderStatusCd.CREATED, false);
        return saved;
    }

    private Breakdown calculateOrThrow(Prepared prepared, PaymentMethod method) {
        try {
            if (marketplaceEnabled()) {
                return marketplacePayments.pricing(prepared.productsCents(), prepared.shippingCents(), method, policy.getCommissionRate());
            }
            return CheckoutPricingCalculator.calculate(prepared.productsCents(), prepared.shippingCents(), method,
                    policy.getCommissionRate());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
    }

    private static PaymentMethod parseMethod(String raw) {
        try {
            return PaymentMethod.fromApiValue(raw);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(MessageCd.INVALID_PAYMENT_METHOD);
        }
    }

    static String fingerprint(Prepared prepared, PaymentMethod method) {
        List<String> parts = new ArrayList<>();
        for (ResolvedCartItem item : prepared.items()) {
            String key = item.product() != null ? "p" + item.product().getId() : "m" + item.model().getId();
            parts.add(key + ":" + item.quantity() + ":" + Objects.toString(item.colorName(), ""));
        }
        parts.sort(String::compareTo);
        parts.add("addr:" + prepared.deliveryAddress().getId());
        parts.add("quote:" + (prepared.quote() == null ? "-" : prepared.quote().getGuid()));
        parts.add("method:" + method.apiValue());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(String.join("|", parts).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private CheckoutSessionResponse sessionResponse(Order order, String url, String status, Breakdown b) {
        return new CheckoutSessionResponse(order.getCheckoutSessionId(), url, status, order.getOrderTotal(),
                stripe.getCurrency(), order.getGuid(), b.paymentMethod().apiValue(), CheckoutBreakdownResponse.of(b));
    }

    private boolean marketplaceEnabled() {
        return marketplacePayments != null && marketplacePayments.enabled();
    }

    private SellerStatus sellerStatus(Company vendor, Long excluded, boolean requireStripe, Instant now) {
        return marketplaceEnabled()
                ? eligibility.evaluatePaymentReadiness(vendor, excluded, marketplacePayments.sellerReady(vendor), now)
                : eligibility.evaluate(vendor, excluded, requireStripe, now);
    }

    private boolean canSimulate() {
        return stripe.isAllowSimulatedOrderCheckout() && !gateway.isConfigured();
    }

    private static String shippingLabel(OrderShippingQuote quote) {
        if (quote == null) return "Frete (Melhor Envio)";
        String carrier = StringUtils.hasText(quote.getCarrierName()) ? quote.getCarrierName().trim() : null;
        String service = StringUtils.hasText(quote.getServiceName()) ? quote.getServiceName().trim() : null;
        if (carrier != null && service != null) return "Frete — " + carrier + " · " + service;
        if (service != null) return "Frete — " + service;
        return "Frete (Melhor Envio)";
    }

    static long toCents(BigDecimal reais) {
        if (reais == null) return 0L;
        return reais.multiply(HUNDRED).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    static BigDecimal fromCents(long cents) {
        return BigDecimal.valueOf(cents).movePointLeft(2).setScale(2, RoundingMode.UNNECESSARY);
    }

    private static String truncate(String value, int max) {
        if (!StringUtils.hasText(value)) return null;
        String trimmed = value.trim();
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }
}
