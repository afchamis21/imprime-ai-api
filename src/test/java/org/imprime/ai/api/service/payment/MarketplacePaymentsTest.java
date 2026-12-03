package org.imprime.ai.api.service.payment;

import org.imprime.ai.api.config.AsaasProperties;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.OrderStatus;
import org.imprime.ai.api.model.enums.OrderStatusCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.OrderRepository;
import org.imprime.ai.api.repo.db.OrderShipmentRepository;
import org.imprime.ai.api.repo.db.OrderShippingQuoteRepository;
import org.imprime.ai.api.service.OrderStatusService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.imprime.ai.api.service.payment.PaymentProvider.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MarketplacePaymentsTest {
    private final PaymentProvider provider = mock(PaymentProvider.class);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final CompanyRepository companies = mock(CompanyRepository.class);
    private final SellerFinancialAccountService sellers = mock(SellerFinancialAccountService.class);
    private final OrderStatusService statuses = mock(OrderStatusService.class);
    private MarketplacePayments payments;
    private Order order;

    @BeforeEach
    void setUp() {
        AsaasProperties properties = new AsaasProperties();
        properties.setEnabled(true);
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        payments = new MarketplacePayments(properties, provider, sellers, companies, orders,
                mock(OrderShipmentRepository.class), mock(OrderShippingQuoteRepository.class), statuses,
                new TransactionTemplate(manager));
        order = new Order();
        order.setId(1L);
        order.setGuid("order-1");
        order.setStatus(StatusCd.ACTIVE);
        order.setVendorId(2L);
        order.setPaymentProvider("ASAAS");
        order.setPaymentReference("cart-1");
        order.setOrderTotal(new BigDecimal("121.99"));
        order.setExternalPaymentId("pay-1");
        order.setSellerNetAmountCents(9000L);
        order.setPaymentSettled(true);
        order.setPayoutStatus("HELD");
        order.setPayoutReleaseAt(Instant.now().minusSeconds(60));

        when(orders.findEligiblePayoutIds(any())).thenReturn(List.of(1L));
        when(orders.findLockedById(1L)).thenReturn(Optional.of(order));
    }

    @Test
    void requiresTheHoldToElapse() {
        order.setPayoutReleaseAt(Instant.now().plusSeconds(60));
        payments.releaseEligiblePayouts();

        assertEquals("HELD", order.getPayoutStatus());
        verifyNoInteractions(provider);
    }

    @Test
    void claimsTheTransferOnceEvenWhenTheProviderResponseIsInconclusive() {
        OrderStatus completed = new OrderStatus();
        completed.setStatusCd(OrderStatusCd.COMPLETED);
        when(statuses.findLatest(order)).thenReturn(completed);
        Company seller = new Company();
        SellerSubaccount account = new SellerSubaccount("acct", "wallet", "test-key");
        when(companies.findById(2L)).thenReturn(Optional.of(seller));
        when(sellers.account(seller)).thenReturn(account);
        when(sellers.pixKey(seller)).thenReturn("test-pix");
        when(provider.getPayment("pay-1"))
                .thenReturn(new Payment("pay-1", "cart-1", 12199, null, PaymentState.RECEIVED, null));
        when(provider.releasePaymentGuarantee(account, "pay-1", 9000)).thenReturn(true);
        when(provider.releaseSellerPayout(account, 9000, "test-pix", "payout-order-1"))
                .thenAnswer(call -> {
                    assertEquals("PROCESSING", order.getPayoutStatus());
                    throw new PaymentGatewayException();
                });

        payments.releaseEligiblePayouts();
        payments.releaseEligiblePayouts();

        assertEquals("PROCESSING", order.getPayoutStatus());
        verify(provider, times(1)).releaseSellerPayout(account, 9000, "test-pix", "payout-order-1");
    }
}
