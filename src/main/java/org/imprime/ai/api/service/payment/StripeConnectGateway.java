package org.imprime.ai.api.service.payment;

import com.stripe.exception.StripeException;
import com.stripe.model.Account;
import com.stripe.model.AccountLink;
import com.stripe.model.checkout.Session;
import com.stripe.net.RequestOptions;
import com.stripe.param.AccountCreateParams;
import com.stripe.param.AccountLinkCreateParams;
import com.stripe.param.checkout.SessionCreateParams;
import com.stripe.param.checkout.SessionExpireParams;
import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.config.StripeConfigProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Ponto único de chamadas à API da Stripe para o fluxo Connect (isolado para facilitar testes).
 * Todas as chamadas de sessão são feitas <em>na conta conectada</em> (header {@code Stripe-Account}).
 */
@Component
@RequiredArgsConstructor
public class StripeConnectGateway {

    private final StripeConfigProperties stripe;

    public boolean isConfigured() {
        return StringUtils.hasText(stripe.getSecretKey());
    }

    public Session createCheckoutSession(SessionCreateParams params, String stripeAccountId, String idempotencyKey)
            throws StripeException {
        return Session.create(params, connectedOptions(stripeAccountId).toBuilderFullCopy()
                .setIdempotencyKey(idempotencyKey)
                .build());
    }

    public Session retrieveCheckoutSession(String sessionId, String stripeAccountId) throws StripeException {
        return Session.retrieve(sessionId, connectedOptions(stripeAccountId));
    }

    public Session expireCheckoutSession(String sessionId, String stripeAccountId) throws StripeException {
        Session session = retrieveCheckoutSession(sessionId, stripeAccountId);
        if (!"open".equals(session.getStatus())) {
            return session;
        }
        return session.expire(SessionExpireParams.builder().build(), connectedOptions(stripeAccountId));
    }

    /** Expira uma sessão legada criada na conta da plataforma (antes do Stripe Connect). */
    public Session expirePlatformCheckoutSession(String sessionId) throws StripeException {
        Session session = Session.retrieve(sessionId, platformOptions(null));
        if (!"open".equals(session.getStatus())) {
            return session;
        }
        return session.expire(SessionExpireParams.builder().build(), platformOptions(null));
    }

    public Account createStandardAccount(String email, String companyGuid) throws StripeException {
        AccountCreateParams.Builder params = AccountCreateParams.builder()
                .setType(AccountCreateParams.Type.STANDARD)
                .setCountry("BR")
                .putMetadata("companyGuid", companyGuid);
        if (StringUtils.hasText(email)) {
            params.setEmail(email);
        }
        return Account.create(params.build(), platformOptions(companyGuid == null ? null : "connect-account:" + companyGuid));
    }

    public Account retrieveAccount(String stripeAccountId) throws StripeException {
        return Account.retrieve(stripeAccountId, platformOptions(null));
    }

    public AccountLink createOnboardingLink(String stripeAccountId) throws StripeException {
        AccountLinkCreateParams params = AccountLinkCreateParams.builder()
                .setAccount(stripeAccountId)
                .setType(AccountLinkCreateParams.Type.ACCOUNT_ONBOARDING)
                .setReturnUrl(stripe.getConnectReturnUrl())
                .setRefreshUrl(stripe.getConnectRefreshUrl())
                .build();
        return AccountLink.create(params, platformOptions(null));
    }

    private RequestOptions platformOptions(String idempotencyKey) {
        RequestOptions.RequestOptionsBuilder builder = RequestOptions.builder().setApiKey(stripe.getSecretKey());
        if (idempotencyKey != null) {
            builder.setIdempotencyKey(idempotencyKey);
        }
        return builder.build();
    }

    private RequestOptions connectedOptions(String stripeAccountId) {
        if (!StringUtils.hasText(stripeAccountId)) {
            throw new IllegalStateException("Conta conectada Stripe ausente");
        }
        return RequestOptions.builder()
                .setApiKey(stripe.getSecretKey())
                .setStripeAccount(stripeAccountId)
                .build();
    }
}
