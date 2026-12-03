package org.imprime.ai.api.notification;

import org.imprime.ai.api.http.response.auth.ConfirmRegistrationEmailCodeResponse;
import org.imprime.ai.api.http.response.auth.SendRegistrationEmailCodeResponse;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.exception.BadRequestException;
import org.imprime.ai.api.model.exception.TooManyRequestsException;
import org.imprime.ai.api.notification.composer.AccountNotificationComposer;
import org.imprime.ai.api.notification.config.NotificationProperties;
import org.imprime.ai.api.notification.messaging.EmailEventPublisher;
import org.imprime.ai.api.notification.messaging.EmailQueueMessage;
import org.imprime.ai.api.notification.security.RegistrationEmailVerification;
import org.imprime.ai.api.notification.security.RegistrationEmailVerificationRepository;
import org.imprime.ai.api.notification.security.RegistrationEmailVerificationService;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.UserRepository;
import org.imprime.ai.api.util.HashUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RegistrationEmailVerificationServiceTest {

    @Mock
    private RegistrationEmailVerificationRepository repository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private CompanyRepository companyRepository;
    @Mock
    private EmailEventPublisher emailEventPublisher;

    private NotificationProperties properties;
    private AccountNotificationComposer composer;
    private RegistrationEmailVerificationService service;
    private Instant now;

    @BeforeEach
    void setUp() {
        now = Instant.parse("2026-12-03T12:00:00Z");
        properties = new NotificationProperties();
        properties.getSecurity().setRegistrationCodeTtl(Duration.ofMinutes(10));
        properties.getSecurity().setRegistrationProofTtl(Duration.ofMinutes(30));
        properties.getSecurity().setRegistrationResendCooldown(Duration.ofSeconds(60));
        properties.getSecurity().setRegistrationMaxAttempts(5);
        properties.getSecurity().setRegistrationMaxSendsPerEmailPerHour(5);
        properties.getSecurity().setRegistrationMaxSendsPerIpPerHour(20);

        composer = new AccountNotificationComposer(properties, userRepository, companyRepository);
        service = new RegistrationEmailVerificationService(
                repository,
                userRepository,
                composer,
                emailEventPublisher,
                properties,
                "unit-test-hmac-secret"
        );
        ReflectionTestUtils.setField(service, "clock", Clock.fixed(now, ZoneOffset.UTC));

        lenient().when(repository.save(any(RegistrationEmailVerification.class)))
                .thenAnswer(inv -> {
                    RegistrationEmailVerification entity = inv.getArgument(0);
                    if (entity.getId() == null) {
                        entity.setId(1L);
                    }
                    return entity;
                });
    }

    @Test
    void sendCodeNormalizesEmailHashesCodeInvalidatesPreviousAndPublishesRequiredEmail() {
        when(userRepository.existsUserByEmailIgnoreCase("lucas@imprimeai.shop")).thenReturn(false);
        when(repository.findTopByEmailOrderByCreatedAtDesc("lucas@imprimeai.shop")).thenReturn(Optional.empty());
        when(repository.countByEmailAndCreatedAtAfter("lucas@imprimeai.shop", now.minus(Duration.ofHours(1))))
                .thenReturn(0L);

        SendRegistrationEmailCodeResponse response =
                service.sendCode("  Lucas@ImprimeAI.shop ", "Lucas", "187.10.20.30");

        assertEquals("lucas@imprimeai.shop", response.email());
        assertEquals(600L, response.expiresInSeconds());
        assertEquals(60L, response.resendAvailableInSeconds());

        verify(repository).invalidatePendingByEmail("lucas@imprimeai.shop", now);

        ArgumentCaptor<RegistrationEmailVerification> entityCaptor =
                ArgumentCaptor.forClass(RegistrationEmailVerification.class);
        verify(repository).save(entityCaptor.capture());

        ArgumentCaptor<EmailQueueMessage> messageCaptor = ArgumentCaptor.forClass(EmailQueueMessage.class);
        verify(emailEventPublisher).publishRequired(messageCaptor.capture());

        EmailQueueMessage mail = messageCaptor.getValue();
        String rawCode = String.valueOf(mail.variables().get("otpCode"));
        assertTrue(rawCode.matches("^\\d{6}$"));
        assertEquals("account/registration-otp", mail.templateName());
        assertEquals("lucas@imprimeai.shop", mail.recipientEmail());

        RegistrationEmailVerification saved = entityCaptor.getValue();
        assertEquals("lucas@imprimeai.shop", saved.getEmail());
        assertNotEquals(rawCode, saved.getCodeHash());
        assertEquals(now.plus(Duration.ofMinutes(10)), saved.getCodeExpiresAt());
        assertEquals(5, saved.getMaxAttempts());
        assertEquals("187.10.20.30", saved.getRequestIp());
    }

    @Test
    void sendCodeRejectsAlreadyRegisteredEmailImmediately() {
        when(userRepository.existsUserByEmailIgnoreCase("existing@imprimeai.shop")).thenReturn(true);

        BadRequestException ex = assertThrows(
                BadRequestException.class,
                () -> service.sendCode("existing@imprimeai.shop", "Ana", "10.0.0.1")
        );

        assertEquals(MessageCd.USER_EMAIL_ALREADY_REGISTERED, ex.getMessageCd());
        verifyNoInteractions(repository);
        verifyNoInteractions(emailEventPublisher);
    }

    @Test
    void sendCodeEnforcesResendCooldown() {
        when(userRepository.existsUserByEmailIgnoreCase("ana@imprimeai.shop")).thenReturn(false);

        RegistrationEmailVerification recent = new RegistrationEmailVerification();
        recent.setEmail("ana@imprimeai.shop");
        recent.setCreatedAt(now.minusSeconds(25));
        when(repository.findTopByEmailOrderByCreatedAtDesc("ana@imprimeai.shop"))
                .thenReturn(Optional.of(recent));

        TooManyRequestsException ex = assertThrows(
                TooManyRequestsException.class,
                () -> service.sendCode("ana@imprimeai.shop", "Ana", "10.0.0.2")
        );

        assertEquals(MessageCd.REGISTRATION_EMAIL_COOLDOWN, ex.getMessageCd());
        verify(repository, never()).save(any());
        verifyNoInteractions(emailEventPublisher);
    }

    @Test
    void sendCodeEnforcesHourlyLimitPerEmailAndPerIp() {
        when(userRepository.existsUserByEmailIgnoreCase("ana@imprimeai.shop")).thenReturn(false);
        when(repository.findTopByEmailOrderByCreatedAtDesc("ana@imprimeai.shop")).thenReturn(Optional.empty());
        when(repository.countByEmailAndCreatedAtAfter("ana@imprimeai.shop", now.minus(Duration.ofHours(1))))
                .thenReturn(5L);

        TooManyRequestsException emailCapEx = assertThrows(
                TooManyRequestsException.class,
                () -> service.sendCode("ana@imprimeai.shop", "Ana", "10.0.0.3")
        );
        assertEquals(MessageCd.REGISTRATION_EMAIL_RATE_LIMIT, emailCapEx.getMessageCd());

        properties.getSecurity().setRegistrationMaxSendsPerIpPerHour(2);
        when(userRepository.existsUserByEmailIgnoreCase(any())).thenReturn(false);
        when(repository.findTopByEmailOrderByCreatedAtDesc(any())).thenReturn(Optional.empty());
        when(repository.countByEmailAndCreatedAtAfter(any(), any())).thenReturn(0L);

        service.sendCode("user1@imprimeai.shop", "U1", "200.1.1.1");
        service.sendCode("user2@imprimeai.shop", "U2", "200.1.1.1");

        TooManyRequestsException ipCapEx = assertThrows(
                TooManyRequestsException.class,
                () -> service.sendCode("user3@imprimeai.shop", "U3", "200.1.1.1")
        );
        assertEquals(MessageCd.REGISTRATION_EMAIL_RATE_LIMIT, ipCapEx.getMessageCd());
    }

    @Test
    void confirmCodeValidatesOtpAndGeneratesHashedProofToken() {
        when(userRepository.existsUserByEmailIgnoreCase("lucas@imprimeai.shop")).thenReturn(false);
        when(repository.findTopByEmailOrderByCreatedAtDesc("lucas@imprimeai.shop")).thenReturn(Optional.empty());
        when(repository.countByEmailAndCreatedAtAfter(any(), any())).thenReturn(0L);

        service.sendCode("lucas@imprimeai.shop", "Lucas", "10.0.0.4");

        ArgumentCaptor<RegistrationEmailVerification> savedCaptor =
                ArgumentCaptor.forClass(RegistrationEmailVerification.class);
        verify(repository).save(savedCaptor.capture());
        RegistrationEmailVerification challenge = savedCaptor.getValue();

        ArgumentCaptor<EmailQueueMessage> mailCaptor = ArgumentCaptor.forClass(EmailQueueMessage.class);
        verify(emailEventPublisher).publishRequired(mailCaptor.capture());
        String rawCode = String.valueOf(mailCaptor.getValue().variables().get("otpCode"));

        when(repository.findTopByEmailAndInvalidatedAtIsNullAndConsumedAtIsNullOrderByCreatedAtDesc(
                "lucas@imprimeai.shop"))
                .thenReturn(Optional.of(challenge));

        ConfirmRegistrationEmailCodeResponse confirm =
                service.confirmCode("LUCAS@imprimeai.shop", rawCode);

        assertEquals("lucas@imprimeai.shop", confirm.email());
        assertNotNull(confirm.emailVerificationToken());
        assertEquals(now.plus(Duration.ofMinutes(30)), confirm.expiresAt());
        assertEquals(now, challenge.getVerifiedAt());
        assertNotEquals(confirm.emailVerificationToken(), challenge.getVerificationTokenHash());
        assertEquals(HashUtil.sha256(confirm.emailVerificationToken()), challenge.getVerificationTokenHash());
    }

    @Test
    void confirmCodeIncrementsAttemptsAndInvalidatesOnFifthFailure() {
        when(userRepository.existsUserByEmailIgnoreCase("lucas@imprimeai.shop")).thenReturn(false);
        when(repository.findTopByEmailOrderByCreatedAtDesc("lucas@imprimeai.shop")).thenReturn(Optional.empty());
        when(repository.countByEmailAndCreatedAtAfter(any(), any())).thenReturn(0L);

        service.sendCode("lucas@imprimeai.shop", "Lucas", "10.0.0.5");

        ArgumentCaptor<RegistrationEmailVerification> savedCaptor =
                ArgumentCaptor.forClass(RegistrationEmailVerification.class);
        verify(repository).save(savedCaptor.capture());
        RegistrationEmailVerification challenge = savedCaptor.getValue();

        ArgumentCaptor<EmailQueueMessage> mailCaptor = ArgumentCaptor.forClass(EmailQueueMessage.class);
        verify(emailEventPublisher).publishRequired(mailCaptor.capture());
        String actualCode = String.valueOf(mailCaptor.getValue().variables().get("otpCode"));
        String wrongCode = "000000".equals(actualCode) ? "111111" : "000000";

        when(repository.findTopByEmailAndInvalidatedAtIsNullAndConsumedAtIsNullOrderByCreatedAtDesc(
                "lucas@imprimeai.shop"))
                .thenReturn(Optional.of(challenge));

        for (int i = 1; i <= 4; i++) {
            BadRequestException wrongEx = assertThrows(
                    BadRequestException.class,
                    () -> service.confirmCode("lucas@imprimeai.shop", wrongCode)
            );
            assertEquals(MessageCd.REGISTRATION_EMAIL_CODE_INVALID, wrongEx.getMessageCd());
            assertEquals(i, challenge.getAttempts());
        }

        BadRequestException lockedEx = assertThrows(
                BadRequestException.class,
                () -> service.confirmCode("lucas@imprimeai.shop", wrongCode)
        );
        assertEquals(MessageCd.REGISTRATION_EMAIL_CODE_TOO_MANY_ATTEMPTS, lockedEx.getMessageCd());
        assertEquals(5, challenge.getAttempts());
        assertEquals(now, challenge.getInvalidatedAt());
    }

    @Test
    void confirmCodeRejectsAndInvalidatesExpiredChallenge() {
        RegistrationEmailVerification expired = new RegistrationEmailVerification();
        expired.setId(9L);
        expired.setEmail("lucas@imprimeai.shop");
        expired.setCodeHash("some-hash");
        expired.setCodeExpiresAt(now.minusSeconds(1));
        expired.setMaxAttempts(5);

        when(repository.findTopByEmailAndInvalidatedAtIsNullAndConsumedAtIsNullOrderByCreatedAtDesc(
                "lucas@imprimeai.shop"))
                .thenReturn(Optional.of(expired));

        BadRequestException ex = assertThrows(
                BadRequestException.class,
                () -> service.confirmCode("lucas@imprimeai.shop", "123456")
        );

        assertEquals(MessageCd.REGISTRATION_EMAIL_CODE_EXPIRED, ex.getMessageCd());
        assertEquals(now, expired.getInvalidatedAt());
        verify(repository).save(expired);
    }

    @Test
    void consumeVerificationTokenConsumesOnceAndRejectsEmailMismatchOrExpiredOrReused() {
        String rawToken = "proof-token-xyz";
        String tokenHash = HashUtil.sha256(rawToken);

        RegistrationEmailVerification verified = new RegistrationEmailVerification();
        verified.setId(55L);
        verified.setEmail("lucas@imprimeai.shop");
        verified.setVerifiedAt(now.minus(Duration.ofMinutes(2)));
        verified.setVerificationTokenHash(tokenHash);
        verified.setVerificationTokenExpiresAt(now.plus(Duration.ofMinutes(28)));

        when(repository.findByVerificationTokenHash(tokenHash)).thenReturn(Optional.of(verified));
        when(repository.markConsumedIfUnused(55L, now)).thenReturn(1);

        Instant verifiedAt = service.consumeVerificationToken("LUCAS@imprimeai.shop", rawToken);
        assertEquals(verified.getVerifiedAt(), verifiedAt);
        verify(repository).markConsumedIfUnused(55L, now);

        BadRequestException mismatchEx = assertThrows(
                BadRequestException.class,
                () -> service.consumeVerificationToken("other@imprimeai.shop", rawToken)
        );
        assertEquals(MessageCd.REGISTRATION_EMAIL_VERIFICATION_EXPIRED, mismatchEx.getMessageCd());

        when(repository.markConsumedIfUnused(55L, now)).thenReturn(0);
        BadRequestException reusedEx = assertThrows(
                BadRequestException.class,
                () -> service.consumeVerificationToken("lucas@imprimeai.shop", rawToken)
        );
        assertEquals(MessageCd.REGISTRATION_EMAIL_VERIFICATION_EXPIRED, reusedEx.getMessageCd());

        verified.setVerificationTokenExpiresAt(now.minusSeconds(1));
        BadRequestException expiredEx = assertThrows(
                BadRequestException.class,
                () -> service.consumeVerificationToken("lucas@imprimeai.shop", rawToken)
        );
        assertEquals(MessageCd.REGISTRATION_EMAIL_VERIFICATION_EXPIRED, expiredEx.getMessageCd());

        BadRequestException missingEx = assertThrows(
                BadRequestException.class,
                () -> service.consumeVerificationToken("lucas@imprimeai.shop", "  ")
        );
        assertEquals(MessageCd.REGISTRATION_EMAIL_VERIFICATION_REQUIRED, missingEx.getMessageCd());
    }

    @Test
    void confirmCodeMethodConfiguresNoRollbackForBadRequestException() throws NoSuchMethodException {
        Method method = RegistrationEmailVerificationService.class.getMethod("confirmCode", String.class, String.class);
        Transactional tx = method.getAnnotation(Transactional.class);
        assertNotNull(tx);
        assertTrue(Arrays.asList(tx.noRollbackFor()).contains(BadRequestException.class));
    }
}
