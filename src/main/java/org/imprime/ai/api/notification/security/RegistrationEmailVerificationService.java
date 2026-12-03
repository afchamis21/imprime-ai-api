package org.imprime.ai.api.notification.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.http.response.auth.ConfirmRegistrationEmailCodeResponse;
import org.imprime.ai.api.http.response.auth.SendRegistrationEmailCodeResponse;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.InternalErrorException;
import org.imprime.ai.api.model.exception.TooManyRequestsException;
import org.imprime.ai.api.notification.composer.AccountNotificationComposer;
import org.imprime.ai.api.notification.config.NotificationProperties;
import org.imprime.ai.api.notification.messaging.EmailEventPublisher;
import org.imprime.ai.api.notification.messaging.EmailQueueMessage;
import org.imprime.ai.api.repo.db.UserRepository;
import org.imprime.ai.api.util.HashUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Gerencia desafios OTP pré-cadastro para garantir que o e-mail seja verificado antes da criação da conta.
 */
@Slf4j
@Service
public class RegistrationEmailVerificationService {
    private static final String DEFAULT_SECRET = "imprime-ai-dev-crypto-key";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+$");
    private static final Pattern OTP_CODE_PATTERN = Pattern.compile("^\\d{6}$");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final RegistrationEmailVerificationRepository repository;
    private final UserRepository userRepository;
    private final AccountNotificationComposer accountNotificationComposer;
    private final EmailEventPublisher emailEventPublisher;
    private final NotificationProperties properties;
    private final byte[] hmacKeyBytes;
    private final Cache<String, AtomicInteger> ipSendRateCache;

    private Clock clock = Clock.systemUTC();

    @Autowired
    public RegistrationEmailVerificationService(
            RegistrationEmailVerificationRepository repository,
            UserRepository userRepository,
            AccountNotificationComposer accountNotificationComposer,
            EmailEventPublisher emailEventPublisher,
            NotificationProperties properties,
            @Value("${imprime.ai.api.crypto.secret:imprime-ai-dev-crypto-key}") String cryptoSecret
    ) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.accountNotificationComposer = accountNotificationComposer;
        this.emailEventPublisher = emailEventPublisher;
        this.properties = properties;
        String effectiveSecret = (cryptoSecret != null && !cryptoSecret.isBlank()) ? cryptoSecret : DEFAULT_SECRET;
        this.hmacKeyBytes = effectiveSecret.getBytes(StandardCharsets.UTF_8);
        this.ipSendRateCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofHours(1))
                .maximumSize(50_000)
                .build();
    }

    void setClock(Clock clock) {
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Transactional
    public SendRegistrationEmailCodeResponse sendCode(
            @Nullable String rawEmail,
            @Nullable String firstName,
            @Nullable String clientIp
    ) {
        String normalizedEmail = normalizeAndValidateEmail(rawEmail);
        Instant now = clock.instant();

        String ipKey = sanitizeIp(clientIp);
        AtomicInteger ipCounter = ipKey != null ? ipSendRateCache.get(ipKey, k -> new AtomicInteger(0)) : null;
        int maxPerIp = Math.max(1, properties.getSecurity().getRegistrationMaxSendsPerIpPerHour());
        if (ipCounter != null && ipCounter.incrementAndGet() > maxPerIp) {
            ipCounter.decrementAndGet();
            throw new TooManyRequestsException(MessageCd.REGISTRATION_EMAIL_RATE_LIMIT);
        }

        try {
            if (userRepository.existsUserByEmailIgnoreCase(normalizedEmail)) {
                throw new BadRequestException(MessageCd.USER_EMAIL_ALREADY_REGISTERED);
            }

            Duration cooldown = resolveDuration(properties.getSecurity().getRegistrationResendCooldown(), Duration.ofSeconds(60));
            repository.findTopByEmailOrderByCreatedAtDesc(normalizedEmail).ifPresent(latest -> {
                if (latest.getCreatedAt() != null && latest.getCreatedAt().plus(cooldown).isAfter(now)) {
                    throw new TooManyRequestsException(MessageCd.REGISTRATION_EMAIL_COOLDOWN);
                }
            });

            int maxPerEmail = Math.max(1, properties.getSecurity().getRegistrationMaxSendsPerEmailPerHour());
            long sentLastHour = repository.countByEmailAndCreatedAtAfter(normalizedEmail, now.minus(Duration.ofHours(1)));
            if (sentLastHour >= maxPerEmail) {
                throw new TooManyRequestsException(MessageCd.REGISTRATION_EMAIL_RATE_LIMIT);
            }

            repository.invalidatePendingByEmail(normalizedEmail, now);

            Duration codeTtl = resolveDuration(properties.getSecurity().getRegistrationCodeTtl(), Duration.ofMinutes(10));
            int maxAttempts = Math.max(1, properties.getSecurity().getRegistrationMaxAttempts());
            String rawCode = generateOtpCode();

            RegistrationEmailVerification challenge = new RegistrationEmailVerification();
            challenge.setEmail(normalizedEmail);
            challenge.setCodeHash(hashOtpCode(normalizedEmail, rawCode));
            challenge.setCodeExpiresAt(now.plus(codeTtl));
            challenge.setAttempts(0);
            challenge.setMaxAttempts(maxAttempts);
            challenge.setRequestIp(ipKey);
            challenge.setCreatedAt(now);
            repository.save(challenge);

            EmailQueueMessage message = accountNotificationComposer.buildRegistrationOtpEmail(
                    normalizedEmail,
                    firstName,
                    rawCode,
                    codeTtl,
                    now
            );
            emailEventPublisher.publishRequired(message);

            return new SendRegistrationEmailCodeResponse(
                    "Enviamos um código de verificação de 6 dígitos para o seu e-mail.",
                    normalizedEmail,
                    codeTtl.toSeconds(),
                    cooldown.toSeconds()
            );
        } catch (RuntimeException ex) {
            // Não penaliza a cota de IP se o envio nem chegou à fila por indisponibilidade de mensageria.
            if (ipCounter != null && ex instanceof org.imprime.ai.api.model.exception.BadGatewayException) {
                ipCounter.decrementAndGet();
            }
            throw ex;
        }
    }

    @Transactional(noRollbackFor = BadRequestException.class)
    public ConfirmRegistrationEmailCodeResponse confirmCode(@Nullable String rawEmail, @Nullable String rawCode) {
        String normalizedEmail = normalizeAndValidateEmail(rawEmail);
        String trimmedCode = rawCode != null ? rawCode.trim() : "";
        if (!OTP_CODE_PATTERN.matcher(trimmedCode).matches()) {
            throw new BadRequestException(MessageCd.REGISTRATION_EMAIL_CODE_INVALID);
        }

        Instant now = clock.instant();
        RegistrationEmailVerification challenge = repository
                .findTopByEmailAndInvalidatedAtIsNullAndConsumedAtIsNullOrderByCreatedAtDesc(normalizedEmail)
                .orElseThrow(() -> new BadRequestException(MessageCd.REGISTRATION_EMAIL_CODE_INVALID));

        if (challenge.getVerifiedAt() != null) {
            throw new BadRequestException(MessageCd.REGISTRATION_EMAIL_CODE_INVALID);
        }

        if (challenge.getCodeExpiresAt() == null || challenge.getCodeExpiresAt().isBefore(now)) {
            challenge.setInvalidatedAt(now);
            repository.save(challenge);
            throw new BadRequestException(MessageCd.REGISTRATION_EMAIL_CODE_EXPIRED);
        }

        if (challenge.getAttempts() >= challenge.getMaxAttempts()) {
            challenge.setInvalidatedAt(now);
            repository.save(challenge);
            throw new BadRequestException(MessageCd.REGISTRATION_EMAIL_CODE_TOO_MANY_ATTEMPTS);
        }

        String expectedHash = hashOtpCode(normalizedEmail, trimmedCode);
        boolean matches = MessageDigest.isEqual(
                expectedHash.getBytes(StandardCharsets.UTF_8),
                challenge.getCodeHash().getBytes(StandardCharsets.UTF_8)
        );
        if (!matches) {
            int nextAttempts = challenge.getAttempts() + 1;
            challenge.setAttempts(nextAttempts);
            if (nextAttempts >= challenge.getMaxAttempts()) {
                challenge.setInvalidatedAt(now);
                repository.save(challenge);
                throw new BadRequestException(MessageCd.REGISTRATION_EMAIL_CODE_TOO_MANY_ATTEMPTS);
            }
            repository.save(challenge);
            throw new BadRequestException(MessageCd.REGISTRATION_EMAIL_CODE_INVALID);
        }

        Duration proofTtl = resolveDuration(properties.getSecurity().getRegistrationProofTtl(), Duration.ofMinutes(30));
        String rawProofToken = generateProofToken();
        Instant proofExpiresAt = now.plus(proofTtl);

        challenge.setVerifiedAt(now);
        challenge.setVerificationTokenHash(HashUtil.sha256(rawProofToken));
        challenge.setVerificationTokenExpiresAt(proofExpiresAt);
        repository.save(challenge);

        return new ConfirmRegistrationEmailCodeResponse(normalizedEmail, rawProofToken, proofExpiresAt);
    }

    @Transactional
    public Instant consumeVerificationToken(@Nullable String rawEmail, @Nullable String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new BadRequestException(MessageCd.REGISTRATION_EMAIL_VERIFICATION_REQUIRED);
        }

        String normalizedEmail = normalizeAndValidateEmail(rawEmail);
        Instant now = clock.instant();
        String tokenHash = HashUtil.sha256(rawToken.trim());

        RegistrationEmailVerification challenge = repository.findByVerificationTokenHash(tokenHash)
                .orElseThrow(() -> new BadRequestException(MessageCd.REGISTRATION_EMAIL_VERIFICATION_EXPIRED));

        if (challenge.getVerifiedAt() == null
                || challenge.getConsumedAt() != null
                || challenge.getInvalidatedAt() != null
                || challenge.getVerificationTokenExpiresAt() == null
                || challenge.getVerificationTokenExpiresAt().isBefore(now)
                || challenge.getEmail() == null
                || !challenge.getEmail().equalsIgnoreCase(normalizedEmail)) {
            throw new BadRequestException(MessageCd.REGISTRATION_EMAIL_VERIFICATION_EXPIRED);
        }

        int updated = repository.markConsumedIfUnused(challenge.getId(), now);
        if (updated != 1) {
            throw new BadRequestException(MessageCd.REGISTRATION_EMAIL_VERIFICATION_EXPIRED);
        }

        return challenge.getVerifiedAt();
    }

    @Scheduled(cron = "${imprime.ai.notification.security.registration-cleanup-cron:0 15 * * * *}")
    @Transactional
    public void cleanupOldChallenges() {
        Instant now = clock.instant();
        Duration retention = resolveDuration(properties.getSecurity().getRegistrationRetention(), Duration.ofHours(24));
        int deleted = repository.deleteExpiredOrConsumedBefore(now.minus(retention), now);
        if (deleted > 0) {
            log.debug("Limpeza de desafios de verificação de cadastro removeu {} registro(s).", deleted);
        }
    }

    public static String normalizeAndValidateEmail(@Nullable String rawEmail) {
        if (rawEmail == null || rawEmail.isBlank()) {
            throw new BadRequestException(MessageCd.MISSING_USER_EMAIL);
        }
        String normalized = rawEmail.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > 255 || !EMAIL_PATTERN.matcher(normalized).matches()) {
            throw new BadRequestException(MessageCd.INVALID_USER_EMAIL);
        }
        int atIndex = normalized.indexOf('@');
        String domain = atIndex >= 0 ? normalized.substring(atIndex + 1) : "";
        if (!domain.contains(".") || domain.startsWith(".") || domain.endsWith(".")) {
            throw new BadRequestException(MessageCd.INVALID_USER_EMAIL);
        }
        return normalized;
    }

    private String hashOtpCode(String normalizedEmail, String rawCode) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(hmacKeyBytes, HMAC_ALGORITHM));
            byte[] digest = mac.doFinal((normalizedEmail + ":" + rawCode).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception ex) {
            log.error("Falha ao calcular HMAC-SHA256 para código OTP", ex);
            throw new InternalErrorException("Erro interno ao processar verificação de e-mail");
        }
    }

    private static String generateOtpCode() {
        return String.format(Locale.ROOT, "%06d", SECURE_RANDOM.nextInt(1_000_000));
    }

    private static String generateProofToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Nullable
    private static String sanitizeIp(@Nullable String clientIp) {
        if (clientIp == null || clientIp.isBlank()) {
            return null;
        }
        String trimmed = clientIp.trim();
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }

    private static Duration resolveDuration(@Nullable Duration configured, Duration fallback) {
        return (configured != null && !configured.isNegative() && !configured.isZero()) ? configured : fallback;
    }
}
