package org.imprime.ai.api.config;

import lombok.Getter;
import lombok.Setter;
import org.imprime.ai.api.service.payment.AsaasPricingCalculator;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Getter
@Setter
@Configuration
@ConfigurationProperties("imprime.ai.asaas")
public class AsaasProperties {
    private boolean enabled;
    private String baseUrl = "https://api-sandbox.asaas.com/v3";
    private String apiKey;
    private String webhookToken;
    private String webhookUrl;
    private String webhookEmail;
    private String returnBaseUrl = "https://imprimeai.shop";
    private String encryptionKey;
    private int escrowDays = 30;
    private long pixFixedCents = AsaasPricingCalculator.ASAAS_PIX_FIXED_CENTS;
}
