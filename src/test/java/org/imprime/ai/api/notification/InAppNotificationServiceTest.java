package org.imprime.ai.api.notification;

import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.notification.config.NotificationProperties;
import org.imprime.ai.api.notification.inapp.InAppNotificationService;
import org.imprime.ai.api.notification.inapp.NotificationCategory;
import org.imprime.ai.api.notification.inapp.NotificationDraft;
import org.imprime.ai.api.notification.inapp.NotificationSocketEvent;
import org.imprime.ai.api.notification.inapp.NotificationAudience;
import org.imprime.ai.api.notification.inapp.NotificationType;
import org.imprime.ai.api.notification.inapp.UserNotification;
import org.imprime.ai.api.notification.inapp.UserNotificationRepository;
import org.imprime.ai.api.util.JsonCodec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InAppNotificationServiceTest {

    private UserNotificationRepository repository;
    private SimpMessagingTemplate messagingTemplate;
    private NotificationProperties properties;
    private InAppNotificationService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        repository = mock(UserNotificationRepository.class);
        messagingTemplate = mock(SimpMessagingTemplate.class);
        ObjectProvider<SimpMessagingTemplate> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(messagingTemplate);
        properties = new NotificationProperties();
        service = new InAppNotificationService(
                repository,
                provider,
                new JsonCodec(),
                properties,
                mock(PlatformTransactionManager.class)
        );
    }

    private NotificationDraft draft(String groupKey) {
        return NotificationDraft.builder()
                .recipientUserId(7L)
                .recipientGuid("user-7")
                .type(NotificationType.ORDER_STATUS_CHANGED)
                .title("Pedido PED-ABC123 a caminho")
                .body("Seu pedido foi postado.")
                .actionPath("/profile?tab=purchases&orderGuid=ord-1")
                .entityType("ORDER")
                .entityGuid("ord-1")
                .metadata(Map.of("orderCode", "PED-ABC123"))
                .dedupeKey("order-status:ord-1:IN_TRANSIT:99:buyer")
                .groupKey(groupKey)
                .build();
    }

    private UserNotification persisted() {
        UserNotification n = new UserNotification();
        n.setId(1L);
        n.setGuid("ntf-1");
        n.setRecipientUserId(7L);
        n.setType(NotificationType.ORDER_STATUS_CHANGED);
        n.setCategory(NotificationCategory.ORDER);
        n.setAudience(NotificationAudience.BUYER);
        n.setTitle("Pedido PED-ABC123 a caminho");
        n.setMetadataJson("{\"orderCode\":\"PED-ABC123\"}");
        n.setGroupCount(1);
        n.setOccurredAt(Instant.now());
        n.setStatus(StatusCd.ACTIVE);
        return n;
    }

    @Test
    void dispatchPersistsAndPushesToUserQueueWithUnreadCount() {
        when(repository.insertIgnoringDuplicates(eq(7L), eq("ORDER_STATUS_CHANGED"), eq("ORDER"), eq("BUYER"),
                anyString(), anyString(), anyString(), eq("ORDER"), eq("ord-1"), isNull(),
                contains("PED-ABC123"), eq("order-status:ord-1:IN_TRANSIT:99:buyer"), anyString(), any()))
                .thenReturn(List.of(1L));
        when(repository.findById(1L)).thenReturn(Optional.of(persisted()));
        when(repository.countByRecipientUserIdAndStatusAndReadAtIsNull(7L, StatusCd.ACTIVE)).thenReturn(3L);

        service.dispatch(List.of(draft(null)));

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(messagingTemplate).convertAndSendToUser(eq("user-7"), eq("/queue/notifications"), payload.capture());
        NotificationSocketEvent event = (NotificationSocketEvent) payload.getValue();
        assertEquals(NotificationSocketEvent.CREATED, event.event());
        assertEquals(3L, event.unreadCount());
        assertNotNull(event.data());
        assertEquals("ntf-1", event.data().guid());
        assertEquals("PED-ABC123", event.data().metadata().get("orderCode").asString());
        verify(repository, never()).upsertGrouped(any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any(), any());
    }

    @Test
    void duplicatedEventIsIgnoredWithoutPush() {
        when(repository.insertIgnoringDuplicates(any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any())).thenReturn(List.of());

        service.dispatch(List.of(draft(null)));

        verify(repository, never()).findById(any());
        verifyNoInteractions(messagingTemplate);
    }

    @Test
    void groupedDraftUsesAtomicUpsert() {
        when(repository.upsertGrouped(any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), eq("chat:abc"), any(), any())).thenReturn(List.of(1L));
        when(repository.findById(1L)).thenReturn(Optional.of(persisted()));

        service.dispatch(List.of(draft("chat:abc")));

        verify(repository).upsertGrouped(any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), eq("chat:abc"), any(), any());
        verify(messagingTemplate).convertAndSendToUser(eq("user-7"), eq("/queue/notifications"), any(Object.class));
    }

    @Test
    void persistenceFailureNeverPropagates() {
        when(repository.insertIgnoringDuplicates(any(), any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any(), any())).thenThrow(new RuntimeException("db down"));

        assertDoesNotThrow(() -> service.dispatch(List.of(draft(null))));
        verifyNoInteractions(messagingTemplate);
    }

    @Test
    void disabledInAppChannelSkipsDispatch() {
        properties.getInApp().setEnabled(false);

        service.dispatch(List.of(draft(null)));

        verifyNoInteractions(repository, messagingTemplate);
    }
}
