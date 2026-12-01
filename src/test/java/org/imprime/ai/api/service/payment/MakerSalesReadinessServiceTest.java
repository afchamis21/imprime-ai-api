package org.imprime.ai.api.service.payment;

import com.stripe.model.Account;
import org.imprime.ai.api.config.CheckoutPolicyProperties;
import org.imprime.ai.api.http.response.maker.SalesReadinessResponse;
import org.imprime.ai.api.http.response.maker.SalesReadinessResponse.Issue;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.OrderRepository;
import org.imprime.ai.api.repo.db.OrderStatusRepository;
import org.imprime.ai.api.service.AdminOrderSlaHelper;
import org.imprime.ai.api.service.MakerCompanyResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MakerSalesReadinessServiceTest {

    private MakerCompanyResolver resolver;
    private StripeConnectGateway gateway;
    private OrderRepository orderRepository;
    private MakerSalesReadinessService service;
    private Company company;

    @BeforeEach
    void setUp() {
        resolver = mock(MakerCompanyResolver.class);
        gateway = mock(StripeConnectGateway.class);
        orderRepository = mock(OrderRepository.class);
        CheckoutPolicyProperties policy = new CheckoutPolicyProperties();
        SellerCheckoutEligibilityService eligibility = new SellerCheckoutEligibilityService(
                policy, orderRepository, mock(OrderStatusRepository.class), mock(AdminOrderSlaHelper.class));
        service = new MakerSalesReadinessService(resolver, mock(CompanyRepository.class), gateway, eligibility, policy);

        company = new Company();
        company.setId(7L);
        company.setStatus(StatusCd.ACTIVE);
        when(resolver.requireActiveMakerCompany()).thenReturn(company);
        when(orderRepository.findPaidOrdersAwaitingShipment(anyLong())).thenReturn(List.of());
        when(orderRepository.countOpenOrdersForVendor(anyLong(), any(), anyLong())).thenReturn(0L);
    }

    private static List<String> codes(SalesReadinessResponse r) {
        return r.issues().stream().map(Issue::code).toList();
    }

    @Test
    void makerWithoutStripeAccountCannotReceivePayments() {
        when(gateway.isConfigured()).thenReturn(true);
        when(orderRepository.countDeliveredOrdersWithoutDispute(7L)).thenReturn(5L);

        SalesReadinessResponse r = service.getReadiness();

        assertThat(r.paymentProvider()).isEqualTo("STRIPE");
        assertThat(r.canReceivePayments()).isFalse();
        assertThat(codes(r)).containsExactly("STRIPE_NOT_CONNECTED");
        assertThat(r.issues().getFirst().severity()).isEqualTo("BLOCKING");
    }

    @Test
    void asaasModeReportsTheFinancialAccountPendingWithoutQueryingStripe() {
        MarketplacePayments payments = mock(MarketplacePayments.class);
        ReflectionTestUtils.setField(service, "marketplacePayments", payments);
        when(payments.enabled()).thenReturn(true);
        when(orderRepository.countDeliveredOrdersWithoutDispute(7L)).thenReturn(5L);
        company.setAsaasAccountId("asaas-account");
        company.setStripeAccountId("acct_existing");

        SalesReadinessResponse r = service.getReadiness();

        assertThat(r.paymentProvider()).isEqualTo("ASAAS");
        assertThat(r.canReceivePayments()).isFalse();
        assertThat(codes(r)).containsExactly("PAYMENT_ACCOUNT_PENDING");
        verifyNoInteractions(gateway);
    }

    @Test
    void listsStripeRequirementsWhenOnboardingIncomplete() throws Exception {
        when(gateway.isConfigured()).thenReturn(true);
        when(orderRepository.countDeliveredOrdersWithoutDispute(7L)).thenReturn(5L);
        company.setStripeAccountId("acct_123");
        Account account = new Account();
        account.setChargesEnabled(false);
        account.setPayoutsEnabled(false);
        account.setDetailsSubmitted(false);
        Account.Requirements req = new Account.Requirements();
        req.setCurrentlyDue(List.of("external_account", "individual.id_number"));
        req.setPastDue(List.of());
        req.setPendingVerification(List.of());
        req.setDisabledReason("requirements.past_due");
        account.setRequirements(req);
        when(gateway.retrieveAccount("acct_123")).thenReturn(account);

        SalesReadinessResponse r = service.getReadiness();

        assertThat(r.canReceivePayments()).isFalse();
        assertThat(codes(r)).containsExactly(
                "STRIPE_ONBOARDING_INCOMPLETE", "STRIPE_CHARGES_DISABLED", "STRIPE_PAYOUTS_DISABLED");
        assertThat(r.issues().getFirst().details()).containsExactly("external_account", "individual.id_number");
        assertThat(r.stripe().disabledReason()).isEqualTo("requirements.past_due");
    }

    @Test
    void readyVerifiedMakerHasNoIssues() throws Exception {
        when(gateway.isConfigured()).thenReturn(true);
        when(orderRepository.countDeliveredOrdersWithoutDispute(7L)).thenReturn(5L);
        company.setStripeAccountId("acct_ok");
        Account account = new Account();
        account.setChargesEnabled(true);
        account.setPayoutsEnabled(true);
        account.setDetailsSubmitted(true);
        when(gateway.retrieveAccount("acct_ok")).thenReturn(account);

        SalesReadinessResponse r = service.getReadiness();

        assertThat(r.canReceivePayments()).isTrue();
        assertThat(r.issues()).isEmpty();
        assertThat(r.sellerTier()).isEqualTo("VERIFIED");
    }

    @Test
    void beginnerOnVacationIsBlockedAndSeesPixLimit() {
        when(gateway.isConfigured()).thenReturn(false); // modo simulado: Stripe não exigida
        when(orderRepository.countDeliveredOrdersWithoutDispute(7L)).thenReturn(1L);
        company.setVacationMode(true);

        SalesReadinessResponse r = service.getReadiness();

        assertThat(r.canReceivePayments()).isFalse();
        assertThat(codes(r)).containsExactly("VACATION_MODE", "BEGINNER_PIX_LIMIT");
        assertThat(r.pixMaxCents()).isEqualTo(8000L);
    }
}
