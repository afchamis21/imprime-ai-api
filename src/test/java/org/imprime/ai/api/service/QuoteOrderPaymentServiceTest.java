package org.imprime.ai.api.service;

import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import org.imprime.ai.api.config.CheckoutPolicyProperties;
import org.imprime.ai.api.config.StripeConfigProperties;
import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.request.payment.CreateQuoteCheckoutRequest;
import org.imprime.ai.api.http.response.CheckoutOptionsResponse;
import org.imprime.ai.api.http.response.CheckoutSessionResponse;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.OrderStatus;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.OrderStatusCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.repo.db.AddressRepository;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.OrderRepository;
import org.imprime.ai.api.repo.db.OrderShippingQuoteRepository;
import org.imprime.ai.api.repo.db.OrderStatusRepository;
import org.imprime.ai.api.service.payment.SellerCheckoutEligibilityService;
import org.imprime.ai.api.service.payment.StripeConnectGateway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
class QuoteOrderPaymentServiceTest {

    private static final String ACCOUNT = "acct_maker";

    @Mock private OrderRepository orders;
    @Mock private OrderStatusService statuses;
    @Mock private OrderStatusRepository orderStatusRepository;
    @Mock private CompanyRepository companyRepository;
    @Mock private StripeConnectGateway gateway;
    @Mock private OrderShippingQuoteRepository shippingQuoteRepository;
    @Mock private AddressRepository addressRepository;
    @Mock private ApplicationEventPublisher publisher;

    private QuoteOrderPaymentService service;
    private Order order;
    private Company vendor;

    @BeforeEach
    void setUp() {
        StripeConfigProperties stripe = new StripeConfigProperties();
        stripe.setSecretKey("sk_test_dummy");
        CheckoutPolicyProperties policy = new CheckoutPolicyProperties();
        QuoteCheckoutService quoteCheckout = new QuoteCheckoutService(
                orders, statuses, stripe, publisher, shippingQuoteRepository, addressRepository);
        SellerCheckoutEligibilityService eligibility = new SellerCheckoutEligibilityService(
                policy, orders, orderStatusRepository, new AdminOrderSlaHelper());
        service = new QuoteOrderPaymentService(quoteCheckout, orders, statuses, companyRepository, stripe, policy,
                gateway, eligibility, shippingQuoteRepository, addressRepository);

        User buyer = new User();
        buyer.setId(10L);
        buyer.setGuid("buyer-guid");
        buyer.setEmail("comprador@exemplo.com");
        ServiceContext.getContext().setUser(buyer);

        vendor = new Company();
        vendor.setId(20L);
        vendor.setGuid("maker-guid");
        vendor.setName("Studio");
        vendor.setStatus(StatusCd.ACTIVE);
        vendor.setVacationMode(false);
        vendor.setStripeAccountId(ACCOUNT);
        vendor.setStripeChargesEnabled(true);
        vendor.setStripePayoutsEnabled(true);

        order = new Order();
        order.setId(77L);
        order.setGuid("quote-order");
        order.setOrderCode("IMP-77");
        order.setBuyerId(10L);
        order.setVendorId(20L);
        order.setServiceAmount(new BigDecimal("100.00"));
        order.setShippingCost(new BigDecimal("20.00"));
        order.setShippingServiceId(1);
        order.setOrderTotal(new BigDecimal("120.00"));

        OrderStatus confirmed = new OrderStatus();
        confirmed.setStatusCd(OrderStatusCd.CONFIRMED);
        when(statuses.findLatest(order)).thenReturn(confirmed);
        when(orders.findLockedByGuid("quote-order")).thenReturn(Optional.of(order));
        when(orders.findOrderByGuid("quote-order")).thenReturn(Optional.of(order));
        when(orders.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(companyRepository.findById(20L)).thenReturn(Optional.of(vendor));
        when(companyRepository.findForUpdateById(20L)).thenReturn(Optional.of(vendor));
        when(orders.countDeliveredOrdersWithoutDispute(20L)).thenReturn(0L);
        when(orders.countOpenOrdersForVendor(eq(20L), any(), anyLong())).thenReturn(0L);
        when(orders.findPaidOrdersAwaitingShipment(20L)).thenReturn(List.of());
        when(gateway.isConfigured()).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        ServiceContext.clear();
    }

    @Test
    void optionsReturnBothTotalsWithoutMutatingOrder() {
        order.setCheckoutSessionId("cs_open");

        CheckoutOptionsResponse options = service.options("quote-order", null);

        assertEquals(12_145L, options.pix().finalTotalCents());
        assertEquals(12_539L, options.card().finalTotalCents());
        assertFalse(options.pixAvailable()); // iniciante, Pix acima de R$ 80,00
        assertEquals("BEGINNER_LIMIT_EXCEEDED", options.pixUnavailableReason());
        assertEquals("cs_open", order.getCheckoutSessionId());
        assertEquals(new BigDecimal("120.00"), order.getOrderTotal());
        verify(orders, never()).save(any());
    }

    @Test
    void cardCreatesDirectChargeOnMakerAccountWithFeeAndQuoteFlowMetadata() throws Exception {
        Session created = new Session();
        created.setId("cs_quote_1");
        created.setUrl("https://checkout.stripe.com/c/pay/cs_quote_1");
        when(gateway.createCheckoutSession(any(), anyString(), anyString())).thenReturn(created);

        CheckoutSessionResponse response = service.create("quote-order",
                new CreateQuoteCheckoutRequest(null, null, "card"));

        ArgumentCaptor<SessionCreateParams> params = ArgumentCaptor.forClass(SessionCreateParams.class);
        verify(gateway).createCheckoutSession(params.capture(), eq(ACCOUNT), anyString());
        SessionCreateParams p = params.getValue();
        assertEquals(List.of(SessionCreateParams.PaymentMethodType.CARD), p.getPaymentMethodTypes());
        assertEquals(3_000L, p.getPaymentIntentData().getApplicationFeeAmount()); // 10% de 100,00 + frete 20,00
        assertEquals(12_539L, p.getLineItems().stream()
                .mapToLong(li -> li.getPriceData().getUnitAmount() * li.getQuantity()).sum());
        assertEquals("quote", p.getMetadata().get(QuoteOrderPaymentService.FLOW_METADATA_KEY));
        assertTrue(p.getSuccessUrl().contains("/chat?order_guid=quote-order"));

        assertEquals("cs_quote_1", order.getCheckoutSessionId());
        assertEquals("card", order.getPaymentMethod());
        assertEquals(new BigDecimal("125.39"), order.getOrderTotal());
        assertEquals(ACCOUNT, order.getStripeAccountId());
        assertEquals(539L, response.breakdown().processingFeeCents());
    }

    @Test
    void pixRejectedOnServerForBeginnerAboveLimit() throws Exception {
        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> service.create("quote-order", new CreateQuoteCheckoutRequest(null, null, "pix")));
        assertEquals(MessageCd.PIX_NOT_ELIGIBLE, ex.getMessageCd());
        verify(gateway, never()).createCheckoutSession(any(), anyString(), anyString());
    }

    @Test
    void createRequiresPaymentMethod() {
        BadRequestException ex = assertThrows(BadRequestException.class,
                () -> service.create("quote-order", new CreateQuoteCheckoutRequest(null, null)));
        assertEquals(MessageCd.INVALID_PAYMENT_METHOD, ex.getMessageCd());
    }

    @Test
    void switchingMethodExpiresPreviousConnectSession() throws Exception {
        when(orders.countDeliveredOrdersWithoutDispute(20L)).thenReturn(5L);
        order.setCheckoutSessionId("cs_old_card");
        order.setStripeAccountId(ACCOUNT);
        order.setPaymentMethod("card");
        order.setCheckoutExpiresAt(Instant.now().plusSeconds(1200));
        Session expired = new Session();
        expired.setId("cs_old_card");
        when(gateway.expireCheckoutSession("cs_old_card", ACCOUNT)).thenReturn(expired);
        Session created = new Session();
        created.setId("cs_new_pix");
        when(gateway.createCheckoutSession(any(), anyString(), anyString())).thenReturn(created);

        service.create("quote-order", new CreateQuoteCheckoutRequest(null, null, "pix"));

        verify(gateway).expireCheckoutSession("cs_old_card", ACCOUNT);
        assertEquals("cs_new_pix", order.getCheckoutSessionId());
        assertEquals("pix", order.getPaymentMethod());
    }

    @Test
    void webhookRecordsPaymentWithoutStartingProduction() {
        order.setPaymentMethod("card");
        order.setCheckoutSessionId("cs_quote_1");
        order.setStripeAccountId(ACCOUNT);
        order.setOrderTotal(new BigDecimal("125.39"));
        order.setCheckoutExpiresAt(Instant.now().plusSeconds(600));
        Session paid = new Session();
        paid.setId("cs_quote_1");
        paid.setClientReferenceId("quote-order");
        paid.setPaymentStatus("paid");
        paid.setCurrency("brl");
        paid.setAmountTotal(12_539L);
        paid.setMetadata(Map.of("orderId", "quote-order", "flow", "quote"));

        service.handleConnectSessionEvent("checkout.session.completed", paid, ACCOUNT);
        service.handleConnectSessionEvent("checkout.session.completed", paid, ACCOUNT);

        assertNotNull(order.getPaymentConfirmedAt());
        verify(statuses, never()).move(any(), any());
        verify(publisher, org.mockito.Mockito.times(1)).publishEvent(any(Object.class));
    }

    @Test
    void expiredSessionKeepsProposalPayableAndRestoresBaseTotal() {
        order.setPaymentMethod("pix");
        order.setCheckoutSessionId("cs_quote_1");
        order.setStripeAccountId(ACCOUNT);
        order.setOrderTotal(new BigDecimal("121.45"));
        order.setProductsCents(10_000L);
        order.setShippingCents(2_000L);
        order.setCheckoutExpiresAt(Instant.now().plusSeconds(600));
        Session session = new Session();
        session.setId("cs_quote_1");
        session.setClientReferenceId("quote-order");
        session.setMetadata(Map.of("orderId", "quote-order", "flow", "quote"));

        service.handleConnectSessionEvent("checkout.session.expired", session, ACCOUNT);

        assertNull(order.getCheckoutExpiresAt());
        assertNull(order.getPaymentConfirmedAt());
        assertEquals(new BigDecimal("120.00"), order.getOrderTotal());
    }
}
