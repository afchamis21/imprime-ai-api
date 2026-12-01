package org.imprime.ai.api.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.model.Account;
import com.stripe.model.Event;
import org.imprime.ai.api.http.response.CheckoutOptionsResponse;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.service.payment.CartCheckoutService;
import org.imprime.ai.api.service.payment.MarketplacePayments;
import org.imprime.ai.api.service.QuoteOrderPaymentService;
import org.imprime.ai.api.http.response.QuotePaymentStatusResponse;
import java.util.Map;
import org.imprime.ai.api.service.payment.StripeConnectOnboardingService;
import com.stripe.model.checkout.Session;
import com.stripe.net.Webhook;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.config.StripeConfigProperties;
import org.imprime.ai.api.service.QuoteCheckoutService;
import org.springframework.util.StringUtils;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.http.auth.JwtAuthenticated;
import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.auth.SkipAuth;
import org.imprime.ai.api.http.request.payment.CompleteCheckoutRequest;
import org.imprime.ai.api.http.request.payment.CreateCheckoutSessionRequest;
import org.imprime.ai.api.http.request.payment.CreateQuoteCheckoutRequest;
import org.imprime.ai.api.http.request.payment.CalculateShippingQuotesRequest;
import org.imprime.ai.api.http.response.BaseResponse;
import org.imprime.ai.api.http.response.CheckoutSessionResponse;
import org.imprime.ai.api.http.response.CompleteCheckoutResponse;
import org.imprime.ai.api.http.response.payment.ShippingQuotesResponse;
import org.imprime.ai.api.service.PaymentService;
import org.imprime.ai.api.service.ShippingQuoteService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/payment")
@Tag(name = "Pagamentos", description = "Criação de checkouts e recebimento de webhooks")
public class PaymentController {
    private final PaymentService paymentService;
    private final ShippingQuoteService shippingQuoteService;
    private final QuoteCheckoutService quoteCheckout;
    private final StripeConfigProperties stripe;
    private final CartCheckoutService cartCheckout;
    private final QuoteOrderPaymentService quoteOrderPayment;
    private final StripeConnectOnboardingService connectOnboarding;
    private final MarketplacePayments marketplacePayments;

    @Operation(
            summary = "Pagar proposta do chat (Pix ou cartão)",
            description = "Cria a cobrança para o `paymentMethod` escolhido, com a taxa de processamento repassada e as travas antifraude do Pix."
    )
    @JwtAuthenticated
    @PostMapping("/quote-orders/{orderGuid}/checkout")
    public ResponseEntity<BaseResponse<CheckoutSessionResponse>> createQuoteCheckout(
            @PathVariable String orderGuid,
            @Valid @RequestBody(required = false) CreateQuoteCheckoutRequest request) {
        CheckoutSessionResponse session = quoteOrderPayment.create(orderGuid, request);
        return BaseResponse.ok(completePaymentIntent(session));
    }

    @Operation(
            summary = "Opções de pagamento da proposta (Pix / Cartão)",
            description = "Recalcula no servidor o total de cada método para a proposta e a cotação de frete escolhida, e informa a elegibilidade do Pix. Não altera o pedido."
    )
    @JwtAuthenticated
    @PostMapping("/quote-orders/{orderGuid}/checkout/options")
    public ResponseEntity<BaseResponse<CheckoutOptionsResponse>> quoteCheckoutOptions(
            @PathVariable String orderGuid,
            @Valid @RequestBody(required = false) CreateQuoteCheckoutRequest request) {
        return BaseResponse.ok(quoteOrderPayment.options(orderGuid, request));
    }

    @JwtAuthenticated
    @PostMapping("/quote-orders/{orderGuid}/confirm")
    public ResponseEntity<BaseResponse<QuotePaymentStatusResponse>> confirmQuoteCheckout(
            @PathVariable String orderGuid,
            @Valid @RequestBody ConfirmQuoteCheckout request) {
        return BaseResponse.ok(quoteOrderPayment.confirm(orderGuid, request.sessionId()));
    }

    public record ConfirmQuoteCheckout(@NotBlank @Size(max = 255) String sessionId) {}

    @JwtAuthenticated
    @PostMapping("/shipping/quotes")
    @Operation(summary = "Calcular opções de frete por Maker", description = "Consulta o Melhor Envio no backend e retorna serviços disponíveis para cada Maker físico do carrinho.")
    public ResponseEntity<BaseResponse<ShippingQuotesResponse>> calculateShippingQuotes(
            @RequestBody CalculateShippingQuotesRequest request) {
        return BaseResponse.ok(shippingQuoteService.calculate(request));
    }

    @Operation(
            summary = "Criar sessão de pagamento",
            description = "Recebe os itens do carrinho, endereço de entrega selecionado e dados do comprador, cria a cobrança no provedor de pagamentos e retorna a URL de redirecionamento (`checkoutUrl`)."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Sessão de checkout criada com sucesso"),
            @ApiResponse(responseCode = "400", description = "Dados do carrinho inválidos ou vazios", content = @Content(schema = @Schema(implementation = BaseResponse.class))),
            @ApiResponse(responseCode = "401", description = "Token JWT ausente, inválido ou expirado", content = @Content(schema = @Schema(implementation = BaseResponse.class)))
    })
    @JwtAuthenticated
    @PostMapping("/checkout")
    public ResponseEntity<BaseResponse<CheckoutSessionResponse>> createCheckoutSession(
            @RequestBody CreateCheckoutSessionRequest request
    ) {
        CheckoutSessionResponse session = cartCheckout.createSession(request);
        return BaseResponse.ok(completePaymentIntent(session));
    }

    @Operation(
            summary = "Opções de pagamento do checkout (Pix / Cartão)",
            description = "Recalcula no servidor o subtotal (banco), o frete (cotação Melhor Envio) e o total final de cada método com a taxa de processamento repassada, e informa se o Pix está liberado pelas regras antifraude do vendedor."
    )
    @JwtAuthenticated
    @PostMapping("/checkout/options")
    public ResponseEntity<BaseResponse<CheckoutOptionsResponse>> checkoutOptions(
            @RequestBody CreateCheckoutSessionRequest request
    ) {
        return BaseResponse.ok(cartCheckout.options(request));
    }

    @Operation(
            summary = "Concluir checkout do carrinho e gerar pedidos",
            description = "Confirma o pagamento do carrinho e persiste pedidos, itens, modelos adquiridos e transições iniciais de status."
    )
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Checkout finalizado e pedidos criados/recuperados com sucesso"),
            @ApiResponse(responseCode = "400", description = "Dados inválidos, endereço ausente ou sessão não paga", content = @Content(schema = @Schema(implementation = BaseResponse.class))),
            @ApiResponse(responseCode = "401", description = "Token JWT ausente, inválido ou expirado", content = @Content(schema = @Schema(implementation = BaseResponse.class))),
            @ApiResponse(responseCode = "403", description = "Endereço não pertence ao usuário autenticado", content = @Content(schema = @Schema(implementation = BaseResponse.class)))
    })
    @JwtAuthenticated
    @PostMapping("/checkout/complete")
    public ResponseEntity<BaseResponse<CompleteCheckoutResponse>> completeCheckout(
            @RequestBody CompleteCheckoutRequest request
    ) {
        CompleteCheckoutResponse cartResult = cartCheckout.complete(request);
        if (cartResult != null) {
            return BaseResponse.ok(cartResult);
        }
        // Fluxo legado (pedido criado só após o pagamento): permitido apenas sem Stripe configurada.
        if (marketplacePayments.enabled() || StringUtils.hasText(stripe.getSecretKey())) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
        return BaseResponse.ok(paymentService.completeCartCheckout(request));
    }

    private CheckoutSessionResponse completePaymentIntent(CheckoutSessionResponse session) {
        return marketplacePayments.finalizeCheckout(session, ServiceContext.getUserOrThrow());
    }

    @SkipAuth
    @PostMapping("/webhook/asaas")
    public ResponseEntity<Void> handleMarketplacePaymentWebhook(
            @RequestHeader(value = "asaas-access-token", required = false) String token,
            @RequestBody String body) {
        marketplacePayments.handleWebhook(token, body, cartCheckout::markPaid, quoteOrderPayment::markPaid);
        return ResponseEntity.noContent().build();
    }

    @Operation(
            summary = "Webhook Stripe Connect (contas conectadas)",
            description = "Recebe eventos das contas conectadas: confirmação/expiração/falha das Checkout Sessions do carrinho (Direct Charges, incluindo Pix assíncrono) e `account.updated`."
    )
    @SkipAuth
    @PostMapping("/webhook/connect")
    public ResponseEntity<String> handleStripeConnectWebhook(
            @RequestBody String payload,
            @RequestHeader(value = "Stripe-Signature", required = false) String sigHeader
    ) {
        if (!StringUtils.hasText(stripe.getConnectWebhookSecret())) return ResponseEntity.status(503).build();
        if (!StringUtils.hasText(sigHeader)) return ResponseEntity.badRequest().build();
        Event event;
        try {
            event = Webhook.constructEvent(payload, sigHeader, stripe.getConnectWebhookSecret());
        } catch (SignatureVerificationException | RuntimeException ex) {
            return ResponseEntity.badRequest().build();
        }
        String type = event.getType();
        if (type != null && type.startsWith("checkout.session.")) {
            if (!(event.getDataObjectDeserializer().getObject().orElse(null) instanceof Session session)) {
                return ResponseEntity.status(503).build();
            }
            Map<String, String> metadata = session.getMetadata() == null ? Map.of() : session.getMetadata();
            if (QuoteOrderPaymentService.FLOW_QUOTE.equals(metadata.get(QuoteOrderPaymentService.FLOW_METADATA_KEY))) {
                quoteOrderPayment.handleConnectSessionEvent(type, session, event.getAccount());
            } else {
                cartCheckout.handleConnectSessionEvent(type, session, event.getAccount());
            }
        } else if ("account.updated".equals(type)) {
            if (event.getDataObjectDeserializer().getObject().orElse(null) instanceof Account account) {
                connectOnboarding.syncAccount(account);
            }
        }
        return ResponseEntity.ok("received");
    }

    @Operation(
            summary = "Webhook de eventos da Stripe",
            description = "Endpoint público chamado pela Stripe para notificar confirmações de pagamento (`checkout.session.completed`)."
    )
    @SkipAuth
    @PostMapping("/webhook")
    public ResponseEntity<String> handleStripeWebhook(
            @RequestBody String payload,
            @RequestHeader(value = "Stripe-Signature", required = false) String sigHeader
    ) {
        if (!StringUtils.hasText(stripe.getWebhookSecret())) return ResponseEntity.status(503).build();
        if (!StringUtils.hasText(sigHeader)) return ResponseEntity.badRequest().build();
        Event event;
        try {
            event = Webhook.constructEvent(payload, sigHeader, stripe.getWebhookSecret());
        } catch (SignatureVerificationException | RuntimeException ex) {
            return ResponseEntity.badRequest().build();
        }
        if ("checkout.session.completed".equals(event.getType())
                || "checkout.session.async_payment_succeeded".equals(event.getType())) {
            if (!(event.getDataObjectDeserializer().getObject().orElse(null) instanceof Session session)) {
                return ResponseEntity.status(503).build();
            }
            quoteCheckout.handleCompletedSession(session);
        }
        return ResponseEntity.ok("received");
    }
}
