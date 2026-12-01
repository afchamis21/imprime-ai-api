package org.imprime.ai.api.service.payment;

import org.imprime.ai.api.config.AsaasProperties;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class PaymentSecretCipherTest {

    @Test
    void encryptsWithUniqueNonceAndAuthenticatesTheAccount() {
        AsaasProperties config = new AsaasProperties();
        config.setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
        PaymentSecretCipher cipher = new PaymentSecretCipher(config);
        String secret = "test-only-credential";

        String first = cipher.encrypt(secret, "seller-a");
        String second = cipher.encrypt(secret, "seller-a");

        assertNotEquals(secret, first);
        assertNotEquals(first, second);
        assertEquals(secret, cipher.decrypt(first, "seller-a"));
        assertThrows(IllegalStateException.class, () -> cipher.decrypt(first, "seller-b"));
    }
}
