package org.imprime.ai.api.service;

import com.stripe.exception.StripeException;
import org.imprime.ai.api.service.payment.MarketplacePayments;
import org.springframework.beans.factory.annotation.Autowired;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.CheckoutPolicyProperties;
import org.imprime.ai.api.config.StripeConfigProperties;
import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.request.payment.CreateQuoteCheckoutRequest;
import org.imprime.ai.api.http.response.CheckoutBreakdownResponse;
import org.imprime.ai.api.http.response.CheckoutOptionsResponse;
import org.imprime.ai.api.http.response.CheckoutSessionResponse;
import org.imprime.ai.api.http.response.QuotePaymentStatusResponse;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.OrderStatusCd;
import org.imprime.ai.api.model.exception.BadGatewayException;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.ConflictException;
import org.imprime.ai.api.model.exception.ForbiddenException;
import org.imprime.ai.api.model.Address;
import org.imprime.ai.api.model.OrderShippingQuote;
import org.imprime.ai.api.model.enums.EntityType;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.NotFoundException;
import org.imprime.ai.api.repo.db.AddressRepository;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.OrderRepository;
import org.imprime.ai.api.repo.db.OrderShippingQuoteRepository;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.Breakdown;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.PaymentMethod;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.PixEligibility;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.SellerTier;
import org.imprime.ai.api.service.payment.SellerCheckoutEligibilityService;
import org.imprime.ai.api.service.payment.SellerCheckoutEligibilityService.SellerStatus;
import org.imprime.ai.api.service.payment.StripeConnectGateway;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Pagamento de pedidos de proposta do chat (Pix ou cartão) com Stripe Connect — Direct Charges.
 *
 * <p>Mesmas regras do carrinho: valores recalculados no servidor (serviço validado + frete Melhor Envio),
 * gross-up da taxa Stripe do método, trava antifraude do Pix e {@code application_fee} = comissão + frete.
 * O pedido já existe ({@code CONFIRMED}, aguardando pagamento); a confirmação apenas registra
 * {@code paymentConfirmedAt}, sem iniciar produção.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QuoteOrderPaymentService {

    /** Marca as sessões de proposta para o webhook Connect despachar ao serviço certo. */
    public static final String FLOW_METADATA_KEY = "flow";
    public static final String FLOW_QUOTE = "quote";
    private static final Duration REUSE_MIN_REMAINING = Duration.ofMinutes(2);

    private final QuoteCheckoutService quoteCheckout;
    private final OrderRepository orders;
    private final OrderStatusService statuses;
    private final CompanyRepository companyRepository;
    private final StripeConfigProperties stripe;
    private final CheckoutPolicyProperties policy;
    private final StripeConnectGateway gateway;
    private final SellerCheckoutEligibilityService eligibility;
    private final OrderShippingQuoteRepository shippingQuoteRepository;
    private final AddressRepository addressRepository;

    @Autowired
    private MarketplacePayments marketplacePayments;

    // ── Opções (seletor Pix / Cartão) ─────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public CheckoutOptionsResponse options(String orderGuid, CreateQuoteCheckoutRequest request) {
        User buyer = ServiceContext.getUserOrThrow();
        Order order = orders.findOrderByGuid(orderGuid)
                .orElseThrow(() -> new NotFoundException(MessageCd.ORDER_NOT_FOUND));
        quoteCheckout.requireBuyer(order, buyer);
        requirePayable(order);

        // Consulta somente leitura: não altera o pedido nem a sessão de pagamento existente.
        long productsCents = toCents(quoteCheckout.resolveServiceSubtotal(order));
        long shippingCents = resolveShippingCentsForPreview(order, buyer, request);

        Company vendor = companyRepository.findById(order.getVendorId())
                .orElseThrow(() -> new BadRequestException(MessageCd.CHECKOUT_ITEM_UNAVAILABLE));
        SellerStatus seller = sellerStatus(vendor, order, !quoteCheckout.canSimulate(), Instant.now());

        Breakdown pix = calculateOrThrow(productsCents, shippingCents, PaymentMethod.PIX);
        Breakdown card = calculateOrThrow(productsCents, shippingCents, PaymentMethod.CARD);
        PixEligibility pixEligibility = CheckoutPricingCalculator.pixEligibility(
                seller.tier(), pix.finalTotalCents(), policy.getBeginnerPixMaxCents());

        return new CheckoutOptionsResponse(
                vendor.getGuid(),
                vendor.getName(),
                seller.canSell(),
                seller.blockReason() == null ? null : seller.blockReason().name(),
                pixEligibility.eligible(),
                pixEligibility.reason() == null ? null : pixEligibility.reason().name(),
                seller.tier() == SellerTier.BEGINNER ? policy.getBeginnerPixMaxCents() : null,
                CheckoutBreakdownResponse.of(pix),
                CheckoutBreakdownResponse.of(card)
        );
    }

    private long resolveShippingCentsForPreview(Order order, User buyer, CreateQuoteCheckoutRequest request) {
        if (request != null && StringUtils.hasText(request.shippingQuoteGuid())) {
            // Mesmas regras de QuoteCheckoutService.applySelectedShippingQuote, sem persistir nada.
            OrderShippingQuote quote = shippingQuoteRepository
                    .findByGuidAndStatus(request.shippingQuoteGuid().trim(), StatusCd.ACTIVE)
                    .orElseThrow(() -> new BadRequestException(MessageCd.SHIPPING_QUOTE_INVALID));
            if (!Objects.equals(quote.getBuyerId(), buyer.getId())
                    || !Objects.equals(quote.getVendorId(), order.getVendorId())
                    || quote.getExpiresAt() == null || !quote.getExpiresAt().isAfter(Instant.now())
                    || (quote.getUsedOrderId() != null && !Objects.equals(quote.getUsedOrderId(), order.getId()))) {
                throw new BadRequestException(MessageCd.SHIPPING_QUOTE_INVALID);
            }
            if (StringUtils.hasText(request.addressGuid())) {
                Address address = addressRepository.findByGuidAndStatus(request.addressGuid().trim(), StatusCd.ACTIVE)
                        .orElseThrow(() -> new BadRequestException(MessageCd.INVALID_ADDRESS_GUID));
                if (!EntityType.USER.equals(address.getOwnerType()) || !Objects.equals(address.getOwnerId(), buyer.getId())) {
                    throw new ForbiddenException();
                }
                if (!Objects.equals(address.getId(), quote.getDeliveryAddressId())) {
                    throw new BadRequestException(MessageCd.SHIPPING_QUOTE_INVALID);
                }
            }
            return toCents(quote.getQuotePrice());
        }
        if (order.getPackageWeight() != null && order.getShippingServiceId() == null) {
            throw new BadRequestException(MessageCd.SHIPPING_QUOTE_INVALID);
        }
        return toCents(order.getShippingCost());
    }

    // ── Criação da sessão ─────────────────────────────────────────────────────────────────────────

    @Transactional
    public CheckoutSessionResponse create(String orderGuid, CreateQuoteCheckoutRequest request) {
        User buyer = ServiceContext.getUserOrThrow();
        PaymentMethod method = parseMethod(request == null ? null : request.paymentMethod());
        boolean asaas = marketplaceEnabled();
        boolean simulated = !asaas && quoteCheckout.canSimulate();
        if (asaas) marketplacePayments.validateBuyer(buyer);
        if (!asaas && !simulated && !gateway.isConfigured()) {
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }

        Order order = quoteCheckout.lock(orderGuid);
        quoteCheckout.requireBuyer(order, buyer);
        requirePayable(order);
        if (marketplacePayments != null && marketplacePayments.owns(order)) {
            if (!asaas) throw new ConflictException(MessageCd.CONFLICT);
            CheckoutSessionResponse saved = reuseMarketplacePayment(order, buyer, request, method);
            if (saved != null) return saved;
            marketplacePayments.cancel(order);
            order.setCheckoutSessionId(null);
        }

        String previousSessionId = order.getCheckoutSessionId();
        String previousAccount = order.getStripeAccountId();
        String previousMethod = order.getPaymentMethod();
        Instant previousExpiry = order.getCheckoutExpiresAt();
        long previousTotalCents = toCents(order.getOrderTotal());

        // Frete: valida e aplica a cotação Melhor Envio escolhida (pode limpar o checkoutSessionId).
        long productsCents = toCents(quoteCheckout.resolveServiceSubtotal(order));
        if (request != null && StringUtils.hasText(request.shippingQuoteGuid())) {
            quoteCheckout.applySelectedShippingQuote(order, buyer, request.shippingQuoteGuid().trim(), request.addressGuid());
        } else if (order.getPackageWeight() != null && order.getShippingServiceId() == null) {
            throw new BadRequestException(MessageCd.SHIPPING_QUOTE_INVALID);
        }
        long shippingCents = toCents(order.getShippingCost());

        Company vendor = companyRepository.findForUpdateById(order.getVendorId())
                .orElseThrow(() -> new BadRequestException(MessageCd.CHECKOUT_ITEM_UNAVAILABLE));
        Instant now = Instant.now();
        SellerStatus seller = sellerStatus(vendor, order, !simulated, now);
        eligibility.assertCanSell(seller);

        Breakdown breakdown = calculateOrThrow(productsCents, shippingCents, method);
        if (method == PaymentMethod.PIX) {
            PixEligibility pix = CheckoutPricingCalculator.pixEligibility(
                    seller.tier(), breakdown.finalTotalCents(), policy.getBeginnerPixMaxCents());
            if (!pix.eligible()) {
                throw new BadRequestException(MessageCd.PIX_NOT_ELIGIBLE);
            }
        }

        // Reaproveita a sessão Connect aberta com o mesmo método e valor.
        if (!asaas && !simulated && previousSessionId != null && previousAccount != null
                && Objects.equals(previousAccount, vendor.getStripeAccountId())
                && method.apiValue().equals(previousMethod)
                && previousExpiry != null && previousExpiry.isAfter(now.plus(REUSE_MIN_REMAINING))
                && previousTotalCents == breakdown.finalTotalCents()) {
            try {
                Session existing = gateway.retrieveCheckoutSession(previousSessionId, previousAccount);
                if ("open".equals(existing.getStatus())
                        && Objects.equals(existing.getAmountTotal(), breakdown.finalTotalCents())) {
                    order.setCheckoutSessionId(previousSessionId);
                    orders.save(order);
                    return response(order, existing.getUrl(), "CREATED", breakdown);
                }
            } catch (StripeException ex) {
                log.warn("Não foi possível reaproveitar a sessão [{}] do pedido [{}]", previousSessionId, orderGuid, ex);
            }
        }

        // Expira a sessão anterior (Connect ou legada da plataforma) para não haver dois links pagáveis.
        if (!simulated && previousSessionId != null && !previousSessionId.startsWith(QuoteCheckoutService.SIMULATED_PREFIX)) {
            expirePrevious(order, previousSessionId, previousAccount);
        }

        applyFinancialSnapshot(order, breakdown, seller, vendor, now, productsCents);
        if (asaas) return marketplacePayments.prepare(order, breakdown, true);

        if (simulated) {
            order.setCheckoutSessionId(QuoteCheckoutService.SIMULATED_PREFIX + UUID.randomUUID());
            orders.save(order);
            return response(order, null, "SIMULATED", breakdown);
        }

        SessionCreateParams params = buildSessionParams(order, vendor, seller, breakdown, buyer);
        try {
            Session session = gateway.createCheckoutSession(params, vendor.getStripeAccountId(),
                    "quote-checkout:" + order.getGuid() + ":" + method.apiValue() + ":"
                            + breakdown.finalTotalCents() + ":" + Objects.toString(previousSessionId, "new"));
            order.setCheckoutSessionId(session.getId());
            orders.save(order);
            return response(order, session.getUrl(), "CREATED", breakdown);
        } catch (StripeException ex) {
            log.error("Falha ao criar Checkout Session Connect da proposta [{}]", orderGuid, ex);
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
    }

    private CheckoutSessionResponse reuseMarketplacePayment(Order order, User buyer, CreateQuoteCheckoutRequest request,
                                                              PaymentMethod method) {
        long products = toCents(quoteCheckout.resolveServiceSubtotal(order));
        long shipping = resolveShippingCentsForPreview(order, buyer, request);
        boolean sameShipping = request == null || !StringUtils.hasText(request.shippingQuoteGuid())
                || shippingQuoteRepository.findByGuidAndStatus(request.shippingQuoteGuid().trim(), StatusCd.ACTIVE)
                        .map(quote -> Objects.equals(quote.getUsedOrderId(), order.getId())).orElse(false);
        if (!method.apiValue().equals(order.getPaymentMethod()) || !sameShipping
                || !Objects.equals(products, order.getProductsCents()) || !Objects.equals(shipping, order.getShippingCents())) {
            return null;
        }
        long total = toCents(order.getOrderTotal());
        Breakdown saved = new Breakdown(method, products, shipping, products + shipping, order.getProcessingFeeCents(),
                total, order.getPlatformFeeCents(), order.getApplicationFeeCents());
        if ("CANCELLED".equals(order.getPayoutStatus())) return null;
        return marketplacePayments.reuse(order, saved);
    }

    private void expirePrevious(Order order, String sessionId, String account) {
        try {
            Session previous = account != null
                    ? gateway.expireCheckoutSession(sessionId, account)
                    : gateway.expirePlatformCheckoutSession(sessionId);
            if ("complete".equals(previous.getStatus())) {
                // A sessão anterior foi paga enquanto o comprador trocava o método: não cria outra cobrança.
                throw new ConflictException(MessageCd.CONFLICT);
            }
        } catch (StripeException ex) {
            log.warn("Falha ao expirar a sessão [{}] do pedido [{}]", sessionId, order.getGuid(), ex);
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
    }

    private void applyFinancialSnapshot(Order order, Breakdown b, SellerStatus seller, Company vendor, Instant now,
                                        long productsCents) {
        order.setServiceAmount(fromCents(productsCents));
        order.setOrderTotal(fromCents(b.finalTotalCents()));
        order.setPaymentMethod(b.paymentMethod().apiValue());
        order.setProductsCents(b.productsCents());
        order.setShippingCents(b.shippingCents());
        order.setProcessingFeeCents(b.processingFeeCents());
        order.setPlatformFeeCents(b.platformCommissionCents());
        order.setApplicationFeeCents(b.applicationFeeCents());
        order.setSellerTier(seller.tier().name());
        order.setStripeAccountId(vendor.getStripeAccountId());
        order.setCheckoutExpiresAt(now.plus(Duration.ofMinutes(Math.max(30, policy.getSessionTtlMinutes()))));
    }

    private SessionCreateParams buildSessionParams(Order order, Company vendor, SellerStatus seller, Breakdown b,
                                                   User buyer) {
        String currency = stripe.getCurrency();
        Map<String, String> metadata = Map.of(
                FLOW_METADATA_KEY, FLOW_QUOTE,
                "orderId", order.getGuid(),
                "sellerId", vendor.getGuid(),
                "paymentMethod", b.paymentMethod().apiValue(),
                "productsCents", Long.toString(b.productsCents()),
                "shippingCents", Long.toString(b.shippingCents()),
                "processingFeeCents", Long.toString(b.processingFeeCents()),
                "platformFeeCents", Long.toString(b.platformCommissionCents()),
                "sellerTier", seller.tier().name(),
                "buyerId", buyer.getGuid()
        );
        String returnUrl = quoteCheckout.checkoutReturnUrl(order.getGuid());

        SessionCreateParams.Builder builder = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setCurrency(currency)
                .addPaymentMethodType(b.paymentMethod() == PaymentMethod.PIX
                        ? SessionCreateParams.PaymentMethodType.PIX
                        : SessionCreateParams.PaymentMethodType.CARD)
                .setClientReferenceId(order.getGuid())
                .setLocale(SessionCreateParams.Locale.PT_BR)
                .setSuccessUrl(returnUrl + "&payment=success&session_id={CHECKOUT_SESSION_ID}")
                .setCancelUrl(returnUrl + "&payment=cancel")
                .setExpiresAt(order.getCheckoutExpiresAt().getEpochSecond())
                .putAllMetadata(metadata)
                .setPaymentIntentData(SessionCreateParams.PaymentIntentData.builder()
                        .setApplicationFeeAmount(b.applicationFeeCents())
                        .putAllMetadata(metadata)
                        .setDescription("Pedido " + Objects.toString(order.getOrderCode(), order.getGuid()))
                        .build());
        if (StringUtils.hasText(buyer.getEmail())) {
            builder.setCustomerEmail(buyer.getEmail());
        }
        if (b.paymentMethod() == PaymentMethod.PIX) {
            long ttl = Math.max(60, Duration.between(Instant.now(), order.getCheckoutExpiresAt()).getSeconds());
            builder.setPaymentMethodOptions(SessionCreateParams.PaymentMethodOptions.builder()
                    .setPix(SessionCreateParams.PaymentMethodOptions.Pix.builder().setExpiresAfterSeconds(ttl).build())
                    .build());
        }

        builder.addLineItem(lineItem(currency, "Impressão 3D sob demanda", b.productsCents()));
        if (b.shippingCents() > 0) {
            builder.addLineItem(lineItem(currency, QuoteCheckoutService.buildShippingLineItemName(order), b.shippingCents()));
        }
        if (b.processingFeeCents() > 0) {
            builder.addLineItem(lineItem(currency, b.paymentMethod() == PaymentMethod.PIX
                    ? "Taxa de processamento (Pix)" : "Taxa de processamento (Cartão)", b.processingFeeCents()));
        }
        return builder.build();
    }

    private static SessionCreateParams.LineItem lineItem(String currency, String name, long cents) {
        return SessionCreateParams.LineItem.builder()
                .setQuantity(1L)
                .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                        .setCurrency(currency)
                        .setUnitAmount(cents)
                        .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder().setName(name).build())
                        .build())
                .build();
    }

    // ── Confirmação (retorno do comprador) e webhook Connect ──────────────────────────────────────

    @Transactional
    public QuotePaymentStatusResponse confirm(String orderGuid, String sessionId) {
        Order order = quoteCheckout.lock(orderGuid);
        quoteCheckout.requireBuyer(order, ServiceContext.getUserOrThrow());
        if (order.getPaymentMethod() == null) {
            // Sessão legada (conta da plataforma, criada antes do Connect).
            quoteCheckout.confirm(orderGuid, sessionId);
            return new QuotePaymentStatusResponse("PAID");
        }
        if (!Objects.equals(order.getCheckoutSessionId(), sessionId)) throw new ForbiddenException();
        if (order.getPaymentConfirmedAt() != null) return new QuotePaymentStatusResponse("PAID");

        if (marketplacePayments != null && marketplacePayments.owns(order)) {
            marketplacePayments.refresh(order, this::markPaid);
            return new QuotePaymentStatusResponse(order.getPaymentConfirmedAt() != null ? "PAID"
                    : order.getCheckoutExpiresAt() == null ? "CANCELLED" : "PENDING");
        }
        if (sessionId.startsWith(QuoteCheckoutService.SIMULATED_PREFIX)) {
            if (!quoteCheckout.canSimulate()) throw new ForbiddenException();
            markPaid(order);
            return new QuotePaymentStatusResponse("PAID");
        }
        try {
            applySessionState(order, gateway.retrieveCheckoutSession(sessionId, order.getStripeAccountId()),
                    order.getStripeAccountId());
        } catch (StripeException ex) {
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
        return new QuotePaymentStatusResponse(order.getPaymentConfirmedAt() != null ? "PAID"
                : order.getCheckoutExpiresAt() == null ? "CANCELLED" : "PENDING");
    }

    @Transactional
    public void handleConnectSessionEvent(String eventType, Session session, String connectedAccountId) {
        Map<String, String> metadata = session.getMetadata();
        String orderGuid = metadata == null ? null : metadata.get("orderId");
        if (!StringUtils.hasText(orderGuid)) return;
        Order order = orders.findLockedByGuid(orderGuid).orElse(null);
        if (order == null || order.getPaymentMethod() == null) {
            log.warn("Webhook Connect [{}] para proposta desconhecida [{}]", eventType, orderGuid);
            return;
        }
        switch (eventType) {
            case "checkout.session.completed", "checkout.session.async_payment_succeeded" ->
                    applySessionState(order, session, connectedAccountId);
            case "checkout.session.async_payment_failed", "checkout.session.expired" -> {
                requireSameSession(order, session, connectedAccountId);
                releaseCheckout(order);
            }
            default -> {
            }
        }
    }

    private void applySessionState(Order order, Session session, String connectedAccountId) {
        requireSameSession(order, session, connectedAccountId);
        if (!"paid".equals(session.getPaymentStatus())) return; // Pix ainda não compensado
        if (!stripe.getCurrency().equalsIgnoreCase(session.getCurrency())
                || !Objects.equals(toCents(order.getOrderTotal()), session.getAmountTotal())) {
            log.error("Sessão paga [{}] diverge da proposta [{}] (valor/moeda)", session.getId(), order.getGuid());
            throw new ConflictException(MessageCd.CONFLICT);
        }
        markPaid(order);
    }

    private void requireSameSession(Order order, Session session, String connectedAccountId) {
        if (!Objects.equals(order.getCheckoutSessionId(), session.getId())
                || !Objects.equals(order.getGuid(), session.getClientReferenceId())
                || !Objects.equals(order.getStripeAccountId(), connectedAccountId)) {
            log.error("Sessão [{}] / conta [{}] não correspondem à proposta [{}]", session.getId(), connectedAccountId,
                    order.getGuid());
            throw new ConflictException(MessageCd.CONFLICT);
        }
    }

    public void markPaid(Order order) {
        if (order.getPaymentConfirmedAt() != null) return;
        order.setPaymentConfirmedAt(Instant.now());
        orders.save(order);
        quoteCheckout.publishQuotePurchased(order);
    }

    /** Sessão expirou/falhou: a proposta continua aceita e pode ser paga de novo (com qualquer método). */
    private void releaseCheckout(Order order) {
        if (order.getPaymentConfirmedAt() != null) return;
        order.setCheckoutExpiresAt(null);
        if (order.getProductsCents() != null && order.getShippingCents() != null) {
            order.setOrderTotal(fromCents(order.getProductsCents() + order.getShippingCents()));
        }
        orders.save(order);
    }

    // ── Utilitários ───────────────────────────────────────────────────────────────────────────────

    private void requirePayable(Order order) {
        quoteCheckout.requireInstantQuoteSlicingValidated(order);
        if (statuses.findLatest(order).getStatusCd() != OrderStatusCd.CONFIRMED
                || order.getVendorId() == null || order.getOrderTotal() == null || order.getOrderTotal().signum() <= 0
                || order.getPaymentConfirmedAt() != null) {
            throw new ConflictException(MessageCd.INVALID_ORDER_STATUS_TRANSITION);
        }
    }

    private Breakdown calculateOrThrow(long productsCents, long shippingCents, PaymentMethod method) {
        try {
            return marketplaceEnabled()
                    ? marketplacePayments.pricing(productsCents, shippingCents, method, policy.getCommissionRate())
                    : CheckoutPricingCalculator.calculate(productsCents, shippingCents, method, policy.getCommissionRate());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
    }

    private boolean marketplaceEnabled() {
        return marketplacePayments != null && marketplacePayments.enabled();
    }

    private SellerStatus sellerStatus(Company vendor, Order order, boolean requireStripe, Instant now) {
        return marketplaceEnabled()
                ? eligibility.evaluatePaymentReadiness(vendor, order.getId(), marketplacePayments.sellerReady(vendor), now)
                : eligibility.evaluate(vendor, order.getId(), requireStripe, now);
    }

    private static PaymentMethod parseMethod(String raw) {
        try {
            return PaymentMethod.fromApiValue(raw);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(MessageCd.INVALID_PAYMENT_METHOD);
        }
    }

    private CheckoutSessionResponse response(Order order, String url, String status, Breakdown b) {
        return new CheckoutSessionResponse(order.getCheckoutSessionId(), url, status, order.getOrderTotal(),
                stripe.getCurrency(), order.getGuid(), b.paymentMethod().apiValue(), CheckoutBreakdownResponse.of(b));
    }

    private static long toCents(BigDecimal reais) {
        if (reais == null) return 0L;
        return reais.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static BigDecimal fromCents(long cents) {
        return BigDecimal.valueOf(cents).movePointLeft(2).setScale(2, RoundingMode.UNNECESSARY);
    }
}
