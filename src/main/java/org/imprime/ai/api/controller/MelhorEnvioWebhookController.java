package org.imprime.ai.api.controller;

import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.config.MelhorEnvioProperties;
import org.imprime.ai.api.http.auth.SkipAuth;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.ForbiddenException;
import org.imprime.ai.api.service.OrderShipmentService;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

@RestController
@RequiredArgsConstructor
public class MelhorEnvioWebhookController {
    private final MelhorEnvioProperties properties;
    private final ObjectMapper json;
    private final OrderShipmentService shipments;

    @SkipAuth
    @PostMapping("/shipping/webhook/melhor-envio")
    public ResponseEntity<Void> receive(@RequestBody byte[] body,
            @RequestHeader(value = "X-ME-Signature", required = false) String signature) {
        if (!verified(body, signature)) throw new ForbiddenException();
        try {
            var event = json.readTree(body);
            var data = event.path("data");
            if ("order.delivered".equals(event.path("event").asText())
                    && "delivered".equals(data.path("status").asText())
                    && StringUtils.hasText(data.path("id").asText())) {
                shipments.confirmWebhookDelivery(data.path("id").asText(), data);
            }
        } catch (JacksonException ex) {
            throw new BadRequestException(MessageCd.VALIDATION_ERROR);
        }
        return ResponseEntity.noContent().build();
    }

    private boolean verified(byte[] body, String signature) {
        String secret = properties.getClientSecret();
        if (!StringUtils.hasText(secret) || !StringUtils.hasText(signature)) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return MessageDigest.isEqual(mac.doFinal(body), Base64.getDecoder().decode(signature));
        } catch (IllegalArgumentException ex) {
            return false;
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
