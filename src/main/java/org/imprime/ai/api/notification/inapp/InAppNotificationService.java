package org.imprime.ai.api.notification.inapp;

import lombok.extern.slf4j.Slf4j;
import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.response.PageResponse;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.NotFoundException;
import org.imprime.ai.api.notification.config.NotificationProperties;
import org.imprime.ai.api.notification.template.NotificationFormatting;
import org.imprime.ai.api.util.JsonCodec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Pageable;
import org.springframework.lang.Nullable;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Persiste notificações in-app e as entrega em tempo real via STOMP ({@code /user/queue/notifications}).
 */
@Slf4j
@Service
public class InAppNotificationService {
    public static final String USER_DESTINATION = "/queue/notifications";

    private static final int TITLE_MAX = 160;
    private static final int BODY_MAX = 500;
    private static final int ACTION_PATH_MAX = 500;

    private final UserNotificationRepository repository;
    private final ObjectProvider<SimpMessagingTemplate> messagingTemplate;
    private final JsonCodec jsonCodec;
    private final NotificationProperties properties;
    private final TransactionTemplate writeTx;
    private Clock clock = Clock.systemUTC();

    public InAppNotificationService(
            UserNotificationRepository repository,
            ObjectProvider<SimpMessagingTemplate> messagingTemplate,
            JsonCodec jsonCodec,
            NotificationProperties properties,
            PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.messagingTemplate = messagingTemplate;
        this.jsonCodec = jsonCodec;
        this.properties = properties;
        this.writeTx = new TransactionTemplate(transactionManager);
        this.writeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void setClock(Clock clock) {
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    // ── Entrega ──────────────────────────────────────────────────────────────

    /**
     * Persiste e entrega cada rascunho em transação própria. Falhas são isoladas por destinatário
     * para nunca afetar o fluxo de negócio que originou o evento.
     */
    public void dispatch(@Nullable List<NotificationDraft> drafts) {
        if (drafts == null || drafts.isEmpty() || !isEnabled()) {
            return;
        }
        for (NotificationDraft draft : drafts) {
            try {
                dispatchOne(draft);
            } catch (Exception ex) {
                log.error("Falha ao gerar notificação in-app [{}] para usuário [{}]: {}",
                        draft != null ? draft.type() : null,
                        draft != null ? draft.recipientUserId() : null,
                        ex.getMessage(), ex);
            }
        }
    }

    private void dispatchOne(NotificationDraft draft) {
        if (draft == null || draft.recipientUserId() == null || draft.type() == null
                || draft.title() == null || draft.title().isBlank()
                || draft.dedupeKey() == null || draft.dedupeKey().isBlank()) {
            return;
        }

        Delivered delivered = writeTx.execute(status -> persist(draft));
        if (delivered != null) {
            push(draft.recipientGuid(), NotificationSocketEvent.created(delivered.response(), delivered.unreadCount()));
        }
    }

    private @Nullable Delivered persist(NotificationDraft draft) {
        Instant now = clock.instant();
        NotificationType type = draft.type();
        String metadata = toMetadataJson(draft.metadata());
        String title = NotificationFormatting.truncate(draft.title().trim(), TITLE_MAX);
        String body = draft.body() != null ? NotificationFormatting.truncate(draft.body().trim(), BODY_MAX) : null;
        String actionPath = draft.actionPath() != null
                ? NotificationFormatting.truncate(draft.actionPath().trim(), ACTION_PATH_MAX)
                : null;
        String guid = UUID.randomUUID().toString();

        List<Long> ids = draft.groupKey() != null && !draft.groupKey().isBlank()
                ? repository.upsertGrouped(
                        draft.recipientUserId(), type.name(), type.getCategory().name(), draft.resolvedAudience().name(),
                        title, body, actionPath, draft.entityType(), draft.entityGuid(), draft.actorUserId(),
                        metadata, draft.dedupeKey(), draft.groupKey(), guid, now)
                : repository.insertIgnoringDuplicates(
                        draft.recipientUserId(), type.name(), type.getCategory().name(), draft.resolvedAudience().name(),
                        title, body, actionPath, draft.entityType(), draft.entityGuid(), draft.actorUserId(),
                        metadata, draft.dedupeKey(), guid, now);

        if (ids == null || ids.isEmpty()) {
            log.debug("Notificação in-app duplicada ignorada: {}", draft.dedupeKey());
            return null;
        }

        UserNotification saved = repository.findById(ids.getFirst()).orElse(null);
        if (saved == null) {
            return null;
        }
        long unread = repository.countByRecipientUserIdAndStatusAndReadAtIsNull(draft.recipientUserId(), StatusCd.ACTIVE);
        return new Delivered(toResponse(saved), unread);
    }

    // ── Consulta / leitura (usuário autenticado) ─────────────────────────────

    @Transactional(readOnly = true)
    public PageResponse<UserNotificationResponse> listMine(
            boolean unreadOnly,
            @Nullable NotificationCategory category,
            Pageable pageable) {
        User caller = ServiceContext.getUserOrThrow();
        return PageResponse.from(
                repository.findFeed(caller.getId(), StatusCd.ACTIVE, unreadOnly, category, pageable)
        ).map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public UnreadNotificationCountResponse countMine() {
        User caller = ServiceContext.getUserOrThrow();
        return new UnreadNotificationCountResponse(unreadCount(caller.getId()));
    }

    @Transactional
    public UserNotificationResponse markRead(String guid) {
        User caller = ServiceContext.getUserOrThrow();
        UserNotification notification = requireOwned(guid, caller);
        if (notification.getReadAt() == null) {
            notification.setReadAt(clock.instant());
            notification = repository.save(notification);
            long unread = unreadCount(caller.getId());
            String readGuid = notification.getGuid();
            afterCommit(() -> push(caller.getGuid(), NotificationSocketEvent.read(readGuid, unread)));
        }
        return toResponse(notification);
    }

    @Transactional
    public UnreadNotificationCountResponse markAllRead(@Nullable NotificationCategory category) {
        User caller = ServiceContext.getUserOrThrow();
        int updated = repository.markAllAsRead(caller.getId(), StatusCd.ACTIVE, category, clock.instant());
        long unread = unreadCount(caller.getId());
        if (updated > 0) {
            afterCommit(() -> push(caller.getGuid(), NotificationSocketEvent.readAll(unread)));
        }
        return new UnreadNotificationCountResponse(unread);
    }

    @Transactional
    public void dismiss(String guid) {
        User caller = ServiceContext.getUserOrThrow();
        UserNotification notification = requireOwned(guid, caller);
        boolean wasUnread = notification.getReadAt() == null;
        notification.setStatus(StatusCd.INACTIVE);
        repository.save(notification);
        if (wasUnread) {
            long unread = unreadCount(caller.getId());
            String dismissedGuid = notification.getGuid();
            afterCommit(() -> push(caller.getGuid(), NotificationSocketEvent.read(dismissedGuid, unread)));
        }
    }

    /**
     * Marca como lidas as notificações de uma entidade (ex.: ao abrir o chat). Usado por outros módulos.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markEntityRead(@Nullable User user, String entityType, @Nullable String entityGuid) {
        if (user == null || user.getId() == null || entityGuid == null || entityGuid.isBlank() || !isEnabled()) {
            return;
        }
        int updated = repository.markEntityAsRead(user.getId(), StatusCd.ACTIVE, entityType, entityGuid, clock.instant());
        if (updated > 0) {
            long unread = unreadCount(user.getId());
            afterCommit(() -> push(user.getGuid(), NotificationSocketEvent.readAll(unread)));
        }
    }

    // ── Retenção ─────────────────────────────────────────────────────────────

    @Scheduled(cron = "${imprime.ai.notification.in-app.cleanup-cron:0 30 3 * * *}")
    @Transactional
    public void archiveOldReadNotifications() {
        if (properties == null || properties.getInApp() == null || properties.getInApp().getReadRetention() == null) {
            return;
        }
        Instant now = clock.instant();
        int archived = repository.archiveReadBefore(now.minus(properties.getInApp().getReadRetention()), now);
        if (archived > 0) {
            log.info("Arquivadas {} notificações in-app lidas antigas", archived);
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private UserNotification requireOwned(String guid, User caller) {
        return repository.findByGuidAndRecipientUserIdAndStatus(guid, caller.getId(), StatusCd.ACTIVE)
                .orElseThrow(() -> new NotFoundException(MessageCd.NOTIFICATION_NOT_FOUND));
    }

    private long unreadCount(Long userId) {
        return repository.countByRecipientUserIdAndStatusAndReadAtIsNull(userId, StatusCd.ACTIVE);
    }

    private boolean isEnabled() {
        return properties == null || properties.getInApp() == null || properties.getInApp().isEnabled();
    }

    private String toMetadataJson(@Nullable Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return "{}";
        }
        try {
            String json = jsonCodec.toJson(metadata);
            return json != null ? json : "{}";
        } catch (Exception ex) {
            log.warn("Metadados de notificação inválidos: {}", ex.getMessage());
            return "{}";
        }
    }

    UserNotificationResponse toResponse(UserNotification n) {
        return new UserNotificationResponse(
                n.getGuid(),
                n.getType(),
                n.getCategory(),
                n.getAudience(),
                n.getTitle(),
                n.getBody(),
                n.getActionPath(),
                n.getEntityType(),
                n.getEntityGuid(),
                n.getGroupCount() != null ? n.getGroupCount() : 1,
                jsonCodec.readTree(n.getMetadataJson()),
                n.getOccurredAt(),
                n.getReadAt(),
                n.getReadAt() != null
        );
    }

    private void push(@Nullable String userGuid, NotificationSocketEvent event) {
        if (userGuid == null || userGuid.isBlank()) {
            return;
        }
        SimpMessagingTemplate template = messagingTemplate.getIfAvailable();
        if (template == null) {
            return;
        }
        try {
            template.convertAndSendToUser(userGuid, USER_DESTINATION, event);
        } catch (Exception ex) {
            // Entrega em tempo real é best-effort: o cliente sincroniza via REST ao reconectar.
            log.warn("Falha ao enviar notificação via WebSocket para [{}]: {}", userGuid, ex.getMessage());
        }
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private record Delivered(UserNotificationResponse response, long unreadCount) {
    }
}
