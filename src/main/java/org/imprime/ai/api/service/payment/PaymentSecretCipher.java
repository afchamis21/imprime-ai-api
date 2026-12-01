package org.imprime.ai.api.service.payment;

import org.imprime.ai.api.config.AsaasProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

@Component
class PaymentSecretCipher {
    private static final int NONCE_BYTES = 12;
    private final SecureRandom random = new SecureRandom();
    private final AsaasProperties properties;

    PaymentSecretCipher(AsaasProperties properties) {
        this.properties = properties;
    }

    void validateKey() {
        key();
    }

    String encrypt(String value, String accountId) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] encrypted = transform(Cipher.ENCRYPT_MODE, nonce, value.getBytes(StandardCharsets.UTF_8), accountId);
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length + encrypted.length)
                .put(nonce).put(encrypted).array());
    }

    String decrypt(String value, String accountId) {
        ByteBuffer buffer = ByteBuffer.wrap(Base64.getDecoder().decode(value));
        byte[] nonce = new byte[NONCE_BYTES];
        buffer.get(nonce);
        byte[] encrypted = new byte[buffer.remaining()];
        buffer.get(encrypted);
        return new String(transform(Cipher.DECRYPT_MODE, nonce, encrypted, accountId), StandardCharsets.UTF_8);
    }

    private byte[] transform(int mode, byte[] nonce, byte[] value, String accountId) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key(), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(accountId.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(value);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Falha ao processar credencial de subconta", ex);
        }
    }

    private SecretKeySpec key() {
        String configured = properties.getEncryptionKey();
        byte[] key = configured == null ? new byte[0] : Base64.getDecoder().decode(configured);
        if (key.length != 32) {
            throw new IllegalStateException("A chave de criptografia deve ter 32 bytes codificados em Base64");
        }
        return new SecretKeySpec(key, "AES");
    }
}
