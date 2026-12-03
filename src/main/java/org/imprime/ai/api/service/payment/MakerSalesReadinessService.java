package org.imprime.ai.api.service.payment;

import com.stripe.exception.StripeException;
import com.stripe.model.Account;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.CheckoutPolicyProperties;
import org.imprime.ai.api.http.response.maker.MakerShippingSettingsResponse;
import org.imprime.ai.api.http.response.maker.SalesReadinessResponse;
import org.imprime.ai.api.http.response.maker.SalesReadinessResponse.Issue;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.service.MakerCompanyResolver;
import org.imprime.ai.api.service.MakerShippingConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.imprime.ai.api.service.payment.CheckoutPricingCalculator.SellerTier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Explica ao maker por que compradores não conseguem pagar seus pedidos e o que falta resolver.
 * Usa exatamente a mesma avaliação do checkout ({@link SellerCheckoutEligibilityService}) e complementa com as
 * exigências da Stripe ({@code requirements}) consultadas ao vivo na conta conectada.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MakerSalesReadinessService {

    public static final String BLOCKING = "BLOCKING";
    public static final String WARNING = "WARNING";
    public static final String INFO = "INFO";

    private final MakerCompanyResolver makerCompanyResolver;
    private final CompanyRepository companyRepository;
    private final StripeConnectGateway gateway;
    private final SellerCheckoutEligibilityService eligibility;
    private final CheckoutPolicyProperties policy;
    @Autowired
    private MarketplacePayments marketplacePayments;
    @Autowired(required = false)
    private MakerShippingConfigService shippingConfigService;

    @Transactional
    public SalesReadinessResponse getReadiness() {
        Company company = makerCompanyResolver.requireActiveMakerCompany();
        Instant now = Instant.now();
        if (marketplacePayments != null && marketplacePayments.enabled()) {
            return marketplaceReadiness(company, now);
        }
        boolean enforced = gateway.isConfigured();

        Account account = null;
        boolean syncFailed = false;
        if (enforced && StringUtils.hasText(company.getStripeAccountId())) {
            try {
                account = gateway.retrieveAccount(company.getStripeAccountId());
                StripeConnectOnboardingService.applyAccount(company, account);
                companyRepository.save(company);
            } catch (StripeException ex) {
                log.warn("Falha ao consultar conta Stripe [{}] para pendências", company.getStripeAccountId(), ex);
                syncFailed = true;
            }
        }

        SellerCheckoutEligibilityService.SellerStatus status = eligibility.evaluate(company, null, enforced, now);
        SalesReadinessResponse.Stripe stripe = toStripe(company, account, syncFailed);
        List<Issue> issues = buildIssues(company, status, stripe, enforced, now);
        boolean beginner = status.tier() == SellerTier.BEGINNER;

        return new SalesReadinessResponse(
                status.canSell(),
                enforced,
                stripe,
                status.tier().name(),
                status.deliveredOrders(),
                policy.getVerifiedMinDeliveredOrders(),
                status.openOrders(),
                beginner ? policy.getBeginnerMaxOpenOrders() : null,
                beginner ? policy.getBeginnerPixMaxCents() : null,
                issues,
                "STRIPE"
        );
    }

    private SalesReadinessResponse marketplaceReadiness(Company company, Instant now) {
        boolean ready;
        try {
            ready = marketplacePayments.sellerReady(company);
        } catch (PaymentGatewayException ex) {
            ready = false;
        }
        var status = eligibility.evaluatePaymentReadiness(company, null, ready, now);
        List<Issue> issues = buildIssues(company, status, null, false, now);
        if (!ready) {
            issues.addFirst(new Issue(company.getAsaasAccountId() == null
                    ? "PAYMENT_ACCOUNT_MISSING" : "PAYMENT_ACCOUNT_PENDING", BLOCKING, List.of()));
        }
        boolean beginner = status.tier() == SellerTier.BEGINNER;
        return new SalesReadinessResponse(status.canSell(), false, toStripe(company, null, false), status.tier().name(),
                status.deliveredOrders(), policy.getVerifiedMinDeliveredOrders(), status.openOrders(),
                beginner ? policy.getBeginnerMaxOpenOrders() : null, beginner ? policy.getBeginnerPixMaxCents() : null,
                issues, "ASAAS");
    }

    private List<Issue> buildIssues(Company company,
                                    SellerCheckoutEligibilityService.SellerStatus status,
                                    SalesReadinessResponse.Stripe stripe,
                                    boolean enforced,
                                    Instant now) {
        List<Issue> issues = new ArrayList<>();

        // 1) Stripe Connect — só bloqueia quando a plataforma tem Stripe configurada (fora do modo simulado).
        if (enforced) {
            if (!stripe.connected()) {
                issues.add(new Issue("STRIPE_NOT_CONNECTED", BLOCKING, List.of()));
            } else if (!stripe.chargesEnabled() || !stripe.payoutsEnabled()) {
                List<String> due = merge(stripe.pastDue(), stripe.currentlyDue());
                if (!stripe.detailsSubmitted()) {
                    issues.add(new Issue("STRIPE_ONBOARDING_INCOMPLETE", BLOCKING, due));
                } else if (!due.isEmpty()) {
                    issues.add(new Issue("STRIPE_REQUIREMENTS_DUE", BLOCKING, due));
                } else if (!stripe.pendingVerification().isEmpty()) {
                    issues.add(new Issue("STRIPE_UNDER_REVIEW", BLOCKING, stripe.pendingVerification()));
                }
                if (!stripe.chargesEnabled()) {
                    issues.add(new Issue("STRIPE_CHARGES_DISABLED", BLOCKING, reason(stripe)));
                }
                if (!stripe.payoutsEnabled()) {
                    issues.add(new Issue("STRIPE_PAYOUTS_DISABLED", BLOCKING, reason(stripe)));
                }
            } else if (!stripe.currentlyDue().isEmpty() || !stripe.pastDue().isEmpty()) {
                // Conta ativa, mas a Stripe já pede dados com prazo: avisar antes de virar bloqueio.
                issues.add(new Issue("STRIPE_REQUIREMENTS_UPCOMING", WARNING,
                        merge(stripe.pastDue(), stripe.currentlyDue())));
            }
        }

        // 2) Loja pausada
        if (company.getSalesPausedAt() != null) {
            issues.add(new Issue("SALES_PAUSED_MANUALLY", BLOCKING,
                    StringUtils.hasText(company.getSalesPausedReason()) ? List.of(company.getSalesPausedReason()) : List.of()));
        }
        if (Boolean.TRUE.equals(company.getVacationMode())) {
            issues.add(new Issue("VACATION_MODE", BLOCKING, List.of()));
        }
        List<String> criticalOrders = eligibility.criticalSlaOrderCodes(company, now);
        if (!criticalOrders.isEmpty()) {
            issues.add(new Issue("CRITICAL_SHIPPING_DELAY", BLOCKING, criticalOrders));
        }

        // 3) Limites de iniciante
        if (status.tier() == SellerTier.BEGINNER) {
            if (status.openOrders() >= policy.getBeginnerMaxOpenOrders()) {
                issues.add(new Issue("OPEN_ORDER_LIMIT_REACHED", BLOCKING,
                        List.of(String.valueOf(status.openOrders()), String.valueOf(policy.getBeginnerMaxOpenOrders()))));
            }
            issues.add(new Issue("BEGINNER_PIX_LIMIT", INFO,
                    List.of(String.valueOf(policy.getBeginnerPixMaxCents()),
                            String.valueOf(status.deliveredOrders()),
                            String.valueOf(policy.getVerifiedMinDeliveredOrders()))));
        }

        // 4) Configuração de envio (avisos não-bloqueantes)
        if (shippingConfigService != null && company != null && company.getId() != null) {
            try {
                MakerShippingSettingsResponse shipping = shippingConfigService.buildSettingsForCompany(company);
                if (!shipping.usingDefaultConfig()) {
                    boolean anyEnabled = shipping.carriers().stream()
                            .anyMatch(c -> c.enabled() && !c.enabledServiceIds().isEmpty());
                    if (!anyEnabled) {
                        issues.add(new Issue("NO_SHIPPING_CARRIER_ENABLED", WARNING, List.of()));
                    } else {
                        for (MakerShippingSettingsResponse.MakerCarrierConfigResponse carrier : shipping.carriers()) {
                            if (carrier.enabled() && carrier.agencyOutOfRegion()) {
                                issues.add(new Issue("SHIPPING_AGENCY_OUT_OF_REGION", WARNING, List.of(carrier.carrierName())));
                            }
                        }
                    }
                }
            } catch (RuntimeException ex) {
                log.debug("Ignorando erro ao avaliar prontidão de envio para company {}: {}",
                        company.getId(), ex.getMessage());
            }
        }
        return issues;
    }

    private static SalesReadinessResponse.Stripe toStripe(Company company, Account account, boolean syncFailed) {
        boolean connected = StringUtils.hasText(company.getStripeAccountId());
        boolean charges = Boolean.TRUE.equals(company.getStripeChargesEnabled());
        boolean payouts = Boolean.TRUE.equals(company.getStripePayoutsEnabled());
        boolean detailsSubmitted = account != null ? Boolean.TRUE.equals(account.getDetailsSubmitted()) : (charges && payouts);
        Account.Requirements req = account != null ? account.getRequirements() : null;
        return new SalesReadinessResponse.Stripe(
                connected,
                charges,
                payouts,
                detailsSubmitted,
                syncFailed,
                req != null ? req.getDisabledReason() : null,
                req != null ? nonNull(req.getCurrentlyDue()) : List.of(),
                req != null ? nonNull(req.getPastDue()) : List.of(),
                req != null ? nonNull(req.getPendingVerification()) : List.of(),
                req != null && req.getCurrentDeadline() != null ? Instant.ofEpochSecond(req.getCurrentDeadline()) : null
        );
    }

    private static List<String> reason(SalesReadinessResponse.Stripe stripe) {
        return StringUtils.hasText(stripe.disabledReason()) ? List.of(stripe.disabledReason()) : List.of();
    }

    private static List<String> nonNull(List<String> values) {
        return values == null ? List.of() : List.copyOf(values);
    }

    private static List<String> merge(List<String> first, List<String> second) {
        List<String> merged = new ArrayList<>(first);
        for (String value : second) {
            if (!merged.contains(value)) merged.add(value);
        }
        return merged;
    }
}
