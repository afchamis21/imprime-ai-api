package org.imprime.ai.api.service.payment;

import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import org.imprime.ai.api.config.CheckoutPolicyProperties;
import org.imprime.ai.api.config.StripeConfigProperties;
import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.request.payment.CheckoutItemRequest;
import org.imprime.ai.api.http.request.payment.CreateCheckoutSessionRequest;
import org.imprime.ai.api.http.response.CheckoutSessionResponse;
import org.imprime.ai.api.model.Address;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.OrderItem;
import org.imprime.ai.api.model.OrderShippingQuote;
import org.imprime.ai.api.model.Product;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.EntityType;
import org.imprime.ai.api.model.enums.MaterialType;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.OrderStatusCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.ConflictException;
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
import org.imprime.ai.api.service.AdminOrderSlaHelper;
import org.imprime.ai.api.service.OrderStatusService;
import org.imprime.ai.api.service.OrderViewAssembler;
import org.imprime.ai.api.service.PaymentService;
import org.imprime.ai.api.service.PaymentService.ResolvedCartItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CartCheckoutServiceTest {

    private static final long VENDOR_ID = 20L;
    private static final String ACCOUNT = "acct_123";

    @Mock private StripeConnectGateway gateway;
    @Mock private PaymentService paymentService;
    @Mock private AddressService addressService;
    @Mock private AddressRepository addressRepository;
    @Mock private CompanyRepository companyRepository;
    @Mock private OrderRepository orderRepository;
    @Mock private OrderItemRepository orderItemRepository;
    @Mock private OrderStatusService orderStatusService;
    @Mock private OrderStatusRepository orderStatusRepository;
    @Mock private OrderViewAssembler orderViewAssembler;
    @Mock private OrderShippingQuoteRepository shippingQuoteRepository;
    @Mock private ProductRepository productRepository;
    @Mock private PurchasedModelRepository purchasedModelRepository;
    @Mock private Model3DRepository model3DRepository;

    private CartCheckoutService service;
    private CheckoutPolicyProperties policy;
    private User buyer;
    private Company vendor;
    private Address buyerAddress;
    private Product product;
    private OrderShippingQuote quote;

    @BeforeEach
    void setUp() {
        StripeConfigProperties stripe = new StripeConfigProperties();
        stripe.setSecretKey("sk_test_dummy");
        policy = new CheckoutPolicyProperties();
        SellerCheckoutEligibilityService eligibility = new SellerCheckoutEligibilityService(
                policy, orderRepository, orderStatusRepository, new AdminOrderSlaHelper());

        service = new CartCheckoutService(stripe, policy, gateway, eligibility, paymentService, addressService,
                addressRepository, companyRepository, orderRepository, orderItemRepository, orderStatusService,
                orderStatusRepository, orderViewAssembler, shippingQuoteRepository, productRepository,
                purchasedModelRepository, model3DRepository);

        buyer = new User();
        buyer.setId(10L);
        buyer.setGuid("buyer-guid");
        buyer.setEmail("comprador@exemplo.com");
        ServiceContext.getContext().setUser(buyer);

        vendor = new Company();
        vendor.setId(VENDOR_ID);
        vendor.setGuid("maker-guid");
        vendor.setName("Studio 3D");
        vendor.setOwnerId(99L);
        vendor.setStatus(StatusCd.ACTIVE);
        vendor.setVacationMode(false);
        vendor.setStripeAccountId(ACCOUNT);
        vendor.setStripeChargesEnabled(true);
        vendor.setStripePayoutsEnabled(true);

        buyerAddress = new Address();
        buyerAddress.setId(100L);
        buyerAddress.setGuid("addr-guid");
        buyerAddress.setOwnerType(EntityType.USER);
        buyerAddress.setOwnerId(10L);
        buyerAddress.setStatus(StatusCd.ACTIVE);

        product = new Product();
        product.setId(501L);
        product.setCompanyId(VENDOR_ID);
        product.setPrice(new BigDecimal("80.00"));

        quote = new OrderShippingQuote();
        quote.setId(700L);
        quote.setGuid("quote-guid");
        quote.setVendorId(VENDOR_ID);
        quote.setBuyerId(10L);
        quote.setDeliveryAddressId(100L);
        quote.setQuotePrice(new BigDecimal("20.00"));
        quote.setServiceName("PAC");
        quote.setCarrierName("Correios");

        when(paymentService.resolveCatalogItemStrict(any())).thenReturn(productItem(VENDOR_ID));
        when(companyRepository.findForUpdateById(VENDOR_ID)).thenReturn(Optional.of(vendor));
        when(companyRepository.findById(VENDOR_ID)).thenReturn(Optional.of(vendor));
        when(addressService.findByGuid("addr-guid")).thenReturn(Optional.of(buyerAddress));
        when(shippingQuoteRepository.findByGuidAndBuyerIdAndVendorIdAndDeliveryAddressIdAndStatusAndExpiresAtAfter(
                eq("quote-guid"), eq(10L), eq(VENDOR_ID), eq(100L), eq(StatusCd.ACTIVE), any(Instant.class)))
                .thenReturn(Optional.of(quote));
        when(orderRepository.findPendingCartCheckouts(anyLong(), anyLong(), any(), any())).thenReturn(List.of());
        when(orderRepository.countDeliveredOrdersWithoutDispute(VENDOR_ID)).thenReturn(0L);
        when(orderRepository.countOpenOrdersForVendor(eq(VENDOR_ID), any(), anyLong())).thenReturn(0L);
        when(orderRepository.findPaidOrdersAwaitingShipment(VENDOR_ID)).thenReturn(List.of());
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            if (o.getId() == null) o.setId(900L);
            return o;
        });
        when(orderViewAssembler.formatOrderCode(anyString())).thenReturn("IMP-0001");
        when(gateway.isConfigured()).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        ServiceContext.clear();
    }

    private ResolvedCartItem productItem(long vendorId) {
        return new ResolvedCartItem(vendorId, product, null, "Suporte", MaterialType.PLA, null, 1,
                new BigDecimal("80.00"), new BigDecimal("80.00"), false);
    }

    private CreateCheckoutSessionRequest request(String method, CheckoutItemRequest... items) {
        List<CheckoutItemRequest> list = items.length == 0
                ? List.of(new CheckoutItemRequest("prod-1", "Suporte", "Studio", "PLA", null, new BigDecimal("1.00"), 1))
                : List.of(items);
        // Preço/total enviados pelo cliente são propositalmente errados: devem ser ignorados.
        return new CreateCheckoutSessionRequest(list, "addr-guid", null, null, null, null, null, "brl",
                new BigDecimal("1.00"), new BigDecimal("0.01"), new BigDecimal("1.01"),
                "https://evil.example/success", "https://evil.example/cancel", List.of("quote-guid"), method);
    }

    private Session stubCreatedSession() throws Exception {
        Session session = new Session();
        session.setId("cs_test_1");
        session.setUrl("https://checkout.stripe.com/c/pay/cs_test_1");
        when(gateway.createCheckoutSession(any(), anyString(), anyString())).thenReturn(session);
        return session;
    }

    @Test
    void cardCheckoutCreatesDirectChargeWithGrossUpFeeLineAndApplicationFee() throws Exception {
        stubCreatedSession();

        CheckoutSessionResponse response = service.createSession(request("card"));

        ArgumentCaptor<SessionCreateParams> params = ArgumentCaptor.forClass(SessionCreateParams.class);
        ArgumentCaptor<String> idempotency = ArgumentCaptor.forClass(String.class);
        verify(gateway).createCheckoutSession(params.capture(), eq(ACCOUNT), idempotency.capture());

        SessionCreateParams p = params.getValue();
        assertEquals(List.of(SessionCreateParams.PaymentMethodType.CARD), p.getPaymentMethodTypes());
        assertEquals(10_456L, sumLineItems(p));
        assertEquals(2_800L, p.getPaymentIntentData().getApplicationFeeAmount()); // 10% de 80,00 + frete 20,00
        assertTrue(p.getLineItems().stream().anyMatch(li ->
                "Taxa de processamento (Cartão)".equals(li.getPriceData().getProductData().getName())
                        && li.getPriceData().getUnitAmount() == 456L));
        assertEquals("https://imprimeai.shop/cart?payment=success&session_id={CHECKOUT_SESSION_ID}", p.getSuccessUrl());

        Map<String, String> metadata = p.getMetadata();
        assertEquals("card", metadata.get("paymentMethod"));
        assertEquals("8000", metadata.get("productsCents"));
        assertEquals("2000", metadata.get("shippingCents"));
        assertEquals("456", metadata.get("processingFeeCents"));
        assertEquals("800", metadata.get("platformFeeCents"));
        assertEquals("BEGINNER", metadata.get("sellerTier"));
        assertEquals("maker-guid", metadata.get("sellerId"));
        assertEquals(metadata, p.getPaymentIntentData().getMetadata());

        assertEquals("cart-checkout:" + metadata.get("orderId") + ":card", idempotency.getValue());
        assertEquals(new BigDecimal("104.56"), response.totalAmount());
        assertEquals(456L, response.breakdown().processingFeeCents());
        assertEquals(900L, quote.getUsedOrderId());
        verify(orderStatusService).move(any(Order.class), eq(OrderStatusCd.CREATED), eq(false));
    }

    @Test
    void pixIsRejectedOnServerForBeginnerAboveLimit() throws Exception {
        // R$ 80 + R$ 20 de frete → Pix R$ 101,20 > teto de R$ 80,00 do iniciante
        BadRequestException ex = assertThrows(BadRequestException.class, () -> service.createSession(request("pix")));

        assertEquals(MessageCd.PIX_NOT_ELIGIBLE, ex.getMessageCd());
        verify(gateway, never()).createCheckoutSession(any(), anyString(), anyString());
        verify(orderRepository, never()).save(any());
    }

    @Test
    void pixIsLockedToPixAndAllowedForVerifiedSeller() throws Exception {
        when(orderRepository.countDeliveredOrdersWithoutDispute(VENDOR_ID)).thenReturn(3L);
        stubCreatedSession();

        service.createSession(request("pix"));

        ArgumentCaptor<SessionCreateParams> params = ArgumentCaptor.forClass(SessionCreateParams.class);
        verify(gateway).createCheckoutSession(params.capture(), eq(ACCOUNT), anyString());
        SessionCreateParams p = params.getValue();
        assertEquals(List.of(SessionCreateParams.PaymentMethodType.PIX), p.getPaymentMethodTypes());
        assertEquals(10_120L, sumLineItems(p));
        assertEquals(2_800L, p.getPaymentIntentData().getApplicationFeeAmount());
        assertEquals("VERIFIED", p.getMetadata().get("sellerTier"));
        assertNotNull(p.getPaymentMethodOptions().getPix().getExpiresAfterSeconds());
    }

    @Test
    void beginnerPixAllowedUnderLimit() throws Exception {
        product.setPrice(new BigDecimal("50.00"));
        when(paymentService.resolveCatalogItemStrict(any())).thenReturn(new ResolvedCartItem(VENDOR_ID, product, null,
                "Chaveiro", MaterialType.PLA, null, 1, new BigDecimal("50.00"), new BigDecimal("50.00"), false));
        stubCreatedSession(); // R$ 50 + R$ 20 → Pix R$ 70,84 ≤ R$ 80,00

        CheckoutSessionResponse response = service.createSession(request("pix"));

        assertEquals("pix", response.paymentMethod());
        assertEquals(7_084L, response.breakdown().finalTotalCents());
    }

    @Test
    void rejectsCartWithMoreThanOneSeller() {
        when(paymentService.resolveCatalogItemStrict(any()))
                .thenReturn(productItem(VENDOR_ID))
                .thenReturn(productItem(21L));
        CheckoutItemRequest a = new CheckoutItemRequest("a", "A", "M1", "PLA", null, BigDecimal.ONE, 1);
        CheckoutItemRequest b = new CheckoutItemRequest("b", "B", "M2", "PLA", null, BigDecimal.ONE, 1);

        BadRequestException ex = assertThrows(BadRequestException.class, () -> service.createSession(request("card", a, b)));
        assertEquals(MessageCd.CHECKOUT_SINGLE_SELLER_REQUIRED, ex.getMessageCd());
    }

    @Test
    void rejectsMakerBuyingFromOwnStore() {
        vendor.setOwnerId(buyer.getId());
        BadRequestException ex = assertThrows(BadRequestException.class, () -> service.options(request("pix")));
        assertEquals(MessageCd.CHECKOUT_OWN_STORE, ex.getMessageCd());
    }

    @Test
    void rejectsStoreMemberBuyingFromOwnCompany() {
        buyer.setCompanyId(VENDOR_ID);
        BadRequestException ex = assertThrows(BadRequestException.class, () -> service.createSession(request("card")));
        assertEquals(MessageCd.CHECKOUT_OWN_STORE, ex.getMessageCd());
    }

    @Test
    void rejectsSellerWithoutActiveConnectedAccount() {
        vendor.setStripePayoutsEnabled(false);
        BadRequestException ex = assertThrows(BadRequestException.class, () -> service.createSession(request("card")));
        assertEquals(MessageCd.SELLER_PAYMENTS_DISABLED, ex.getMessageCd());
    }

    @Test
    void rejectsPausedStore() {
        vendor.setSalesPausedAt(Instant.now());
        BadRequestException ex = assertThrows(BadRequestException.class, () -> service.createSession(request("card")));
        assertEquals(MessageCd.SELLER_SALES_PAUSED, ex.getMessageCd());
    }

    @Test
    void rejectsBeginnerAtOpenOrderLimit() {
        when(orderRepository.countOpenOrdersForVendor(eq(VENDOR_ID), any(), anyLong())).thenReturn(3L);
        BadRequestException ex = assertThrows(BadRequestException.class, () -> service.createSession(request("card")));
        assertEquals(MessageCd.SELLER_OPEN_ORDER_LIMIT_REACHED, ex.getMessageCd());
    }

    @Test
    void verifiedSellerIsNotLimitedByOpenOrders() throws Exception {
        when(orderRepository.countDeliveredOrdersWithoutDispute(VENDOR_ID)).thenReturn(10L);
        when(orderRepository.countOpenOrdersForVendor(eq(VENDOR_ID), any(), anyLong())).thenReturn(50L);
        stubCreatedSession();
        assertNotNull(service.createSession(request("card")).checkoutUrl());
    }

    @Test
    void rejectsUnknownPaymentMethod() {
        BadRequestException ex = assertThrows(BadRequestException.class, () -> service.createSession(request("boleto")));
        assertEquals(MessageCd.INVALID_PAYMENT_METHOD, ex.getMessageCd());
    }

    @Test
    void rejectsPhysicalOrderWithoutShippingQuote() {
        CreateCheckoutSessionRequest noQuote = new CreateCheckoutSessionRequest(
                request("card").items(), "addr-guid", null, null, null, null, null, "brl",
                null, null, null, null, null, List.of(), "card");
        BadRequestException ex = assertThrows(BadRequestException.class, () -> service.createSession(noQuote));
        assertEquals(MessageCd.SHIPPING_QUOTE_INVALID, ex.getMessageCd());
    }

    // ── Webhook Connect ─────────────────────────────────────────────────────────────────────────

    private Order pendingOrder() {
        Order order = new Order();
        order.setId(900L);
        order.setGuid("order-guid");
        order.setBuyerId(10L);
        order.setVendorId(VENDOR_ID);
        order.setPaymentMethod("card");
        order.setCheckoutSessionId("cs_test_1");
        order.setStripeAccountId(ACCOUNT);
        order.setOrderTotal(new BigDecimal("104.56"));
        order.setCheckoutExpiresAt(Instant.now().plusSeconds(600));
        when(orderRepository.findLockedByGuid("order-guid")).thenReturn(Optional.of(order));
        return order;
    }

    private Session paidSession(long amount) {
        Session session = new Session();
        session.setId("cs_test_1");
        session.setClientReferenceId("order-guid");
        session.setPaymentStatus("paid");
        session.setCurrency("brl");
        session.setAmountTotal(amount);
        session.setMetadata(Map.of("orderId", "order-guid"));
        return session;
    }

    @Test
    void webhookConfirmsPaidOrderIdempotently() {
        Order order = pendingOrder();
        OrderItem item = new OrderItem();
        item.setProductId(501L);
        item.setQuantity(1);
        when(orderItemRepository.findAllByOrderIdAndStatusOrderByIdAsc(900L, StatusCd.ACTIVE)).thenReturn(List.of(item));
        product.setSalesCount(0);
        when(productRepository.findById(501L)).thenReturn(Optional.of(product));

        service.handleConnectSessionEvent("checkout.session.completed", paidSession(10_456L), ACCOUNT);
        service.handleConnectSessionEvent("checkout.session.completed", paidSession(10_456L), ACCOUNT);

        assertNotNull(order.getPaymentConfirmedAt());
        assertEquals(1, product.getSalesCount());
        verify(orderStatusService).move(order, OrderStatusCd.CONFIRMED);
    }

    @Test
    void webhookIgnoresUnpaidPixUntilAsyncSuccess() {
        Order order = pendingOrder();
        Session session = paidSession(10_456L);
        session.setPaymentStatus("unpaid");

        service.handleConnectSessionEvent("checkout.session.completed", session, ACCOUNT);

        assertNull(order.getPaymentConfirmedAt());
    }

    @Test
    void webhookRejectsSessionFromAnotherConnectedAccount() {
        Order order = pendingOrder();
        assertThrows(ConflictException.class, () ->
                service.handleConnectSessionEvent("checkout.session.completed", paidSession(10_456L), "acct_other"));
        assertNull(order.getPaymentConfirmedAt());
    }

    @Test
    void webhookRejectsAmountMismatch() {
        Order order = pendingOrder();
        assertThrows(ConflictException.class, () ->
                service.handleConnectSessionEvent("checkout.session.completed", paidSession(100L), ACCOUNT));
        assertNull(order.getPaymentConfirmedAt());
    }

    @Test
    void webhookExpiredCancelsOrderAndReleasesShippingQuote() {
        Order order = pendingOrder();
        quote.setUsedOrderId(900L);
        when(shippingQuoteRepository.findAllByUsedOrderIdAndStatus(900L, StatusCd.ACTIVE)).thenReturn(List.of(quote));
        Session session = paidSession(10_456L);
        session.setPaymentStatus("unpaid");

        service.handleConnectSessionEvent("checkout.session.expired", session, ACCOUNT);

        assertNull(order.getCheckoutExpiresAt());
        assertNull(quote.getUsedOrderId());
        verify(orderStatusService).move(order, OrderStatusCd.CANCELLED, false);
    }

    private static long sumLineItems(SessionCreateParams params) {
        return params.getLineItems().stream()
                .mapToLong(li -> li.getPriceData().getUnitAmount() * li.getQuantity())
                .sum();
    }
}
