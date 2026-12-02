package org.imprime.ai.api.service.payment;

import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.config.AsaasProperties;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.ForbiddenException;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@Component
class AsaasPaymentProvider implements PaymentProvider {
    private final AsaasProperties properties;
    private final ObjectMapper json;
    private final RestClient client;

    AsaasPaymentProvider(AsaasProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(12));
        client = RestClient.builder().baseUrl(properties.getBaseUrl()).requestFactory(factory)
                .defaultHeader("User-Agent", "ImprimeAI/1.0").build();
    }

    @Override
    public SellerSubaccount createSellerSubaccount(SellerData seller) {
        if (!StringUtils.hasText(properties.getWebhookUrl()) || !StringUtils.hasText(properties.getWebhookEmail())
                || properties.getWebhookToken() == null
                || properties.getWebhookToken().length() < 32) {
            log.warn("Subconta Asaas não criada: configure ASAAS_WEBHOOK_URL, ASAAS_WEBHOOK_EMAIL e "
                    + "ASAAS_WEBHOOK_TOKEN (mínimo 32 caracteres). urlPresente={}, emailPresente={}, tokenValido={}",
                    StringUtils.hasText(properties.getWebhookUrl()), StringUtils.hasText(properties.getWebhookEmail()),
                    properties.getWebhookToken() != null && properties.getWebhookToken().length() >= 32);
            throw new PaymentGatewayException(true);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", seller.name());
        body.put("cpfCnpj", seller.document());
        body.put("email", seller.email());
        body.put("mobilePhone", seller.phone());
        body.put("address", seller.address());
        body.put("addressNumber", seller.addressNumber());
        if (seller.complement() != null) body.put("complement", seller.complement());
        body.put("province", seller.neighborhood());
        body.put("postalCode", seller.postalCode());
        body.put("incomeValue", seller.monthlyIncome());
        if (seller.birthDate() != null) body.put("birthDate", seller.birthDate().toString());
        if (seller.companyType() != null) body.put("companyType", seller.companyType());
        body.put("webhooks", List.of(Map.of(
                "name", "Imprime AI", "url", properties.getWebhookUrl(), "email", properties.getWebhookEmail(),
                "enabled", true, "interrupted", false, "apiVersion", 3, "sendType", "SEQUENTIALLY",
                "authToken", properties.getWebhookToken(),
                "events", List.of("TRANSFER_DONE", "TRANSFER_FAILED", "TRANSFER_CANCELLED"))));
        JsonNode result = main(HttpMethod.POST, "/accounts", body);
        return new SellerSubaccount(required(result, "id"), required(result, "walletId"), required(result, "apiKey"));
    }

    @Override
    public void configureSellerEscrow(SellerSubaccount seller) {
        if (properties.getEscrowDays() < 7) throw new IllegalStateException("Escrow deve ter ao menos 7 dias");
        main(HttpMethod.POST, "/accounts/" + identifier(seller.accountId()) + "/escrow",
                Map.of("enabled", true, "isFeePayer", false, "daysToExpire", properties.getEscrowDays()));
    }

    @Override
    public boolean sellerReady(SellerSubaccount seller) {
        JsonNode escrow = main(HttpMethod.GET, "/accounts/" + identifier(seller.accountId()) + "/escrow", null);
        return escrow.path("enabled").asBoolean() && escrow.path("daysToExpire").asInt() >= 7
                && "APPROVED".equals(call(HttpMethod.GET, "/myAccount/status", seller.apiKey(), null)
                .path("general").asText());
    }

    @Override
    public List<OnboardingDocument> onboardingDocuments(SellerSubaccount seller) {
        JsonNode result = call(HttpMethod.GET, "/myAccount/documents", seller.apiKey(), null);
        JsonNode groups = result.isArray() ? result : result.path("data");
        if (!groups.isArray()) throw new PaymentGatewayException();
        List<OnboardingDocument> documents = new java.util.ArrayList<>();
        for (JsonNode group : groups) {
            documents.add(new OnboardingDocument(required(group, "id"), required(group, "type"),
                    group.path("status").asText(), group.path("description").asText(null),
                    StringUtils.hasText(group.path("onboardingUrl").asText())));
        }
        return List.copyOf(documents);
    }

    @Override
    public void uploadOnboardingDocument(SellerSubaccount seller, String groupId, String type,
                                         byte[] contents, String filename, String contentType) {
        OnboardingDocument document = onboardingDocuments(seller).stream()
                .filter(group -> group.id().equals(groupId) && group.type().equals(type)
                        && !group.externalSubmissionRequired())
                .findFirst().orElseThrow(() -> new BadRequestException(MessageCd.VALIDATION_ERROR));
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(contentType));
        var resource = new ByteArrayResource(contents) {
            @Override public String getFilename() {
                return filename;
            }
        };
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("documentFile", new HttpEntity<>(resource, headers));
        body.add("type", document.type());
        call(HttpMethod.POST, "/myAccount/documents/" + identifier(document.id()), seller.apiKey(), body);
    }

    @Override
    public Payment createPayment(OrderData order) {
        JsonNode customers = main(HttpMethod.GET, "/customers?cpfCnpj=" + identifier(order.buyerDocument()), null);
        JsonNode customer = customers.path("data").path(0);
        if (customer.isMissingNode()) {
            customer = main(HttpMethod.POST, "/customers", Map.of("name", order.buyerName(),
                    "cpfCnpj", order.buyerDocument(), "email", order.buyerEmail(), "notificationDisabled", true));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("customer", required(customer, "id"));
        body.put("billingType", switch (order.method()) { case PIX -> "PIX"; case CARD -> "CREDIT_CARD"; });
        body.put("value", money(order.totalCents()));
        body.put("dueDate", order.dueDate().toString());
        body.put("externalReference", order.reference());
        body.put("description", "Pedido Imprime AI");
        String baseUrl = properties.getReturnBaseUrl().replaceFirst("/$","");
        String path = order.reference().startsWith("quote-") ? "/chat" : "/cart";
        body.put("callback", Map.of("successUrl", baseUrl + path + "?payment=success&session_id="
                + identifier(order.reference()) + "&order_guid=" + identifier(order.orderGuid()), "autoRedirect", true));
        body.put("split", List.of(Map.of("walletId", order.walletId(), "fixedValue", money(order.sellerNetCents()))));
        return payment(main(HttpMethod.POST, "/payments", body), false);
    }

    @Override
    public Payment findPayment(String reference) {
        JsonNode matches = main(HttpMethod.GET, "/payments?externalReference=" + identifier(reference), null).path("data");
        if (!matches.isArray() || matches.size() > 1) throw new PaymentGatewayException();
        return matches.isEmpty() ? null : payment(matches.path(0), false);
    }

    @Override
    public Payment getPayment(String paymentId) {
        return payment(main(HttpMethod.GET, paymentPath(paymentId), null), true);
    }

    @Override
    public void cancelPayment(String paymentId) {
        JsonNode deleted = main(HttpMethod.DELETE, paymentPath(paymentId), null);
        if (!deleted.path("deleted").asBoolean()) throw new PaymentGatewayException();
    }

    @Override
    public PaymentState refundPayment(String paymentId, Long amountCents) {
        JsonNode result = main(HttpMethod.POST, paymentPath(paymentId) + "/refund",
                amountCents == null ? Map.of() : Map.of("value", money(amountCents)));
        return state(result.path("status").asText());
    }

    @Override
    public boolean releasePaymentGuarantee(SellerSubaccount seller, String paymentId, long expectedCents) {
        JsonNode splits = call(HttpMethod.GET, "/payments/splits/received?paymentId=" + identifier(paymentId),
                seller.apiKey(), null).path("data");
        if (splits.size() != 1) return false;
        JsonNode split = splits.path(0);
        if (!"DONE".equals(split.path("status").asText()) || !paymentId.equals(split.path("payment").path("id").asText())
                || cents(split.path("totalValue")) != expectedCents) return false;
        JsonNode escrow = call(HttpMethod.GET, paymentPath(paymentId) + "/escrow", seller.apiKey(), null);
        String status = escrow.path("status").asText();
        if ("ACTIVE".equals(status)) {
            call(HttpMethod.POST, "/escrow/" + identifier(required(escrow, "id")) + "/finish", seller.apiKey(), Map.of());
            return true;
        }
        return "FINISHED".equals(status) || "EXPIRED".equals(status);
    }

    @Override
    public Transfer releaseSellerPayout(SellerSubaccount seller, long amountCents, String pixKey, String idempotencyKey) {
        return transfer(call(HttpMethod.POST, "/transfers", seller.apiKey(), Map.of(
                "value", money(amountCents), "operationType", "PIX", "pixAddressKey", pixKey,
                "pixAddressKeyType", pixKey.length() == 11 ? "CPF" : "CNPJ", "externalReference", idempotencyKey)));
    }

    @Override
    public Transfer getTransfer(SellerSubaccount seller, String transferId) {
        return transfer(call(HttpMethod.GET, "/transfers/" + identifier(transferId), seller.apiKey(), null));
    }

    @Override
    public WebhookEvent parseWebhookEvent(String token, String body) {
        String expected = properties.getWebhookToken();
        if (!StringUtils.hasText(expected) || token == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            throw new ForbiddenException();
        }
        try {
            JsonNode event = json.readTree(body);
            String type = event.path("event").asText();
            String id = event.path("id").asText();
            return switch (type) {
                case "PAYMENT_CONFIRMED", "PAYMENT_RECEIVED", "PAYMENT_REFUNDED", "PAYMENT_REFUND_IN_PROGRESS",
                     "PAYMENT_PARTIALLY_REFUNDED", "PAYMENT_REFUND_DENIED", "PAYMENT_CHARGEBACK_REQUESTED",
                     "PAYMENT_CHARGEBACK_DISPUTE", "PAYMENT_AWAITING_CHARGEBACK_REVERSAL", "PAYMENT_DELETED" ->
                        new WebhookEvent(id, payment(event.path("payment"), false), null, "PAYMENT_REFUND_DENIED".equals(type));
                case "TRANSFER_DONE", "TRANSFER_FAILED", "TRANSFER_CANCELLED" ->
                        new WebhookEvent(id, null, transfer(event.path("transfer")), false);
                default -> new WebhookEvent(id, null, null, false);
            };
        } catch (JacksonException ex) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
    }

    private Payment payment(JsonNode data, boolean includePix) {
        String id = required(data, "id");
        PaymentState state = data.path("deleted").asBoolean() ? PaymentState.CANCELLED : state(data.path("status").asText());
        PixCode pix = null;
        if (includePix && state == PaymentState.PENDING && "PIX".equals(data.path("billingType").asText())) {
            JsonNode qr = main(HttpMethod.GET, paymentPath(id) + "/pixQrCode", null);
            pix = new PixCode(required(qr, "payload"), required(qr, "encodedImage"), required(qr, "expirationDate"));
        }
        return new Payment(id, data.path("externalReference").asText(), cents(data.path("value")),
                data.path("invoiceUrl").asText(null), state, pix);
    }

    private static PaymentState state(String status) {
        return switch (status) {
            case "CONFIRMED" -> PaymentState.CONFIRMED;
            case "RECEIVED" -> PaymentState.RECEIVED;
            case "REFUNDED" -> PaymentState.REFUNDED;
            case "REFUND_REQUESTED", "REFUND_IN_PROGRESS" -> PaymentState.REFUND_PENDING;
            case "CHARGEBACK_REQUESTED", "CHARGEBACK_DISPUTE", "AWAITING_CHARGEBACK_REVERSAL",
                 "PARTIALLY_REFUNDED" -> PaymentState.BLOCKED;
            case "DELETED" -> PaymentState.CANCELLED;
            default -> PaymentState.PENDING;
        };
    }

    private static Transfer transfer(JsonNode data) {
        TransferState state = switch (data.path("status").asText()) {
            case "DONE" -> TransferState.PAID;
            case "FAILED", "CANCELLED" -> TransferState.FAILED;
            default -> TransferState.PROCESSING;
        };
        return new Transfer(required(data, "id"), data.path("externalReference").asText(),
                cents(data.path("value")), state);
    }

    private JsonNode main(HttpMethod method, String path, Object body) {
        return call(method, path, properties.getApiKey(), body);
    }

    private JsonNode call(HttpMethod method, String path, String key, Object body) {
        if (!StringUtils.hasText(key)) {
            log.warn("Chamada Asaas {} {} não enviada: chave de API ausente (ASAAS_API_KEY ou chave da subconta)",
                    method, logPath(path));
            throw new PaymentGatewayException(true);
        }
        try {
            var request = client.method(method).uri(path).header("access_token", key).accept(MediaType.APPLICATION_JSON);
            if (body != null) request.contentType(body instanceof MultiValueMap ? MediaType.MULTIPART_FORM_DATA : MediaType.APPLICATION_JSON).body(body);
            return Objects.requireNonNullElseGet(request.retrieve().body(JsonNode.class), json::createObjectNode);
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            log.warn("Asaas recusou {} {}: HTTP {} {}", method, logPath(path), status, errorSummary(ex));
            throw new PaymentGatewayException(status == 400 || status == 401 || status == 403
                    || status == 404 || status == 422);
        } catch (RestClientException ex) {
            log.warn("Falha de comunicação com o Asaas em {} {}: {}", method, logPath(path), ex.getMessage());
            throw new PaymentGatewayException();
        }
    }

    /** Caminho sem identificadores, para não registrar ids de contas e pagamentos. */
    private static String logPath(String path) {
        return path.replaceAll("/[a-zA-Z0-9_-]*\\d[a-zA-Z0-9_-]*", "/{id}");
    }

    /** Códigos e descrições de erro do Asaas ({"errors":[{"code","description"}]}), sem o corpo enviado. */
    private String errorSummary(RestClientResponseException ex) {
        try {
            JsonNode errors = json.readTree(ex.getResponseBodyAsString()).path("errors");
            if (!errors.isArray() || errors.isEmpty()) return "";
            List<String> parts = new java.util.ArrayList<>();
            errors.forEach(error -> parts.add(error.path("code").asText() + ": " + error.path("description").asText()));
            return String.join("; ", parts);
        } catch (JacksonException | IllegalArgumentException e) {
            return "";
        }
    }

    private static String paymentPath(String id) {
        return "/payments/" + identifier(id);
    }

    private static String identifier(String id) {
        if (id == null || !id.matches("[a-zA-Z0-9_-]+")) throw new PaymentGatewayException();
        return id;
    }

    private static String required(JsonNode data, String field) {
        String value = data.path(field).asText();
        if (!StringUtils.hasText(value)) throw new PaymentGatewayException();
        return value;
    }

    private static long cents(JsonNode value) {
        if (!value.isNumber()) throw new PaymentGatewayException();
        return value.decimalValue().movePointRight(2).longValueExact();
    }

    private static BigDecimal money(long cents) {
        return BigDecimal.valueOf(cents, 2);
    }
}
