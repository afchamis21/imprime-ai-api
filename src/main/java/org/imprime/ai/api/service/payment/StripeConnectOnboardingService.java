package org.imprime.ai.api.service.payment;

import com.stripe.exception.StripeException;
import com.stripe.model.Account;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.response.maker.StripeConnectStatusResponse;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.exception.BadGatewayException;
import org.imprime.ai.api.model.exception.NotFoundException;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.service.MakerCompanyResolver;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Instant;

/**
 * Onboarding mínimo do maker no Stripe Connect (conta Standard: a conta conectada paga as taxas da Stripe nas
 * Direct Charges, sem custo mensal de plataforma). O status é sincronizado pelo webhook {@code account.updated}
 * e também sob demanda quando o maker volta do onboarding.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StripeConnectOnboardingService {

    private final MakerCompanyResolver makerCompanyResolver;
    private final CompanyRepository companyRepository;
    private final StripeConnectGateway gateway;

    @Transactional
    public StripeConnectStatusResponse startOnboarding() {
        requireStripe();
        User caller = ServiceContext.getUserOrThrow();
        Company company = companyRepository.findForUpdateById(makerCompanyResolver.requireActiveMakerCompany().getId())
                .orElseThrow(() -> new NotFoundException(MessageCd.MAKER_NOT_FOUND));
        try {
            if (!StringUtils.hasText(company.getStripeAccountId())) {
                Account account = gateway.createStandardAccount(caller.getEmail(), company.getGuid());
                company.setStripeAccountId(account.getId());
                applyAccount(company, account);
                companyRepository.save(company);
            }
            String url = gateway.createOnboardingLink(company.getStripeAccountId()).getUrl();
            return toResponse(company, false, url);
        } catch (StripeException ex) {
            log.error("Falha no onboarding Stripe Connect da empresa [{}]", company.getGuid(), ex);
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
    }

    @Transactional
    public StripeConnectStatusResponse refreshStatus() {
        Company company = makerCompanyResolver.requireActiveMakerCompany();
        if (!StringUtils.hasText(company.getStripeAccountId()) || !gateway.isConfigured()) {
            return toResponse(company, false, null);
        }
        try {
            Account account = gateway.retrieveAccount(company.getStripeAccountId());
            applyAccount(company, account);
            companyRepository.save(company);
            return toResponse(company, Boolean.TRUE.equals(account.getDetailsSubmitted()), null);
        } catch (StripeException ex) {
            log.warn("Falha ao consultar conta Stripe [{}]", company.getStripeAccountId(), ex);
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
    }

    /** Chamado pelo webhook Connect {@code account.updated}. */
    @Transactional
    public void syncAccount(Account account) {
        if (account == null || !StringUtils.hasText(account.getId())) return;
        companyRepository.findByStripeAccountId(account.getId()).ifPresent(company -> {
            applyAccount(company, account);
            companyRepository.save(company);
        });
    }

    private static void applyAccount(Company company, Account account) {
        company.setStripeChargesEnabled(Boolean.TRUE.equals(account.getChargesEnabled()));
        company.setStripePayoutsEnabled(Boolean.TRUE.equals(account.getPayoutsEnabled()));
        company.setStripeAccountSyncedAt(Instant.now());
    }

    private static StripeConnectStatusResponse toResponse(Company company, boolean detailsSubmitted, String url) {
        boolean charges = Boolean.TRUE.equals(company.getStripeChargesEnabled());
        boolean payouts = Boolean.TRUE.equals(company.getStripePayoutsEnabled());
        return new StripeConnectStatusResponse(
                StringUtils.hasText(company.getStripeAccountId()),
                charges,
                payouts,
                detailsSubmitted || (charges && payouts),
                url
        );
    }

    private void requireStripe() {
        if (!gateway.isConfigured()) {
            throw new BadGatewayException(MessageCd.BAD_GATEWAY);
        }
    }
}
