package org.imprime.ai.api.notification;

import org.imprime.ai.api.model.Chat;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.MessageType;
import org.imprime.ai.api.model.enums.OrderStatusCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.notification.chat.ChatActiveViewCache;
import org.imprime.ai.api.notification.event.ChatMessageRecordedEvent;
import org.imprime.ai.api.notification.event.FilamentLowStockNotificationEvent;
import org.imprime.ai.api.notification.event.OrderStatusChangedNotificationEvent;
import org.imprime.ai.api.notification.event.PayoutNotificationEvent;
import org.imprime.ai.api.notification.event.SupportTicketNotificationEvent;
import org.imprime.ai.api.notification.inapp.InAppNotificationComposer;
import org.imprime.ai.api.notification.inapp.NotificationAudience;
import org.imprime.ai.api.notification.inapp.NotificationDraft;
import org.imprime.ai.api.notification.inapp.NotificationType;
import org.imprime.ai.api.repo.db.ChatRepository;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.Model3DRepository;
import org.imprime.ai.api.repo.db.OrderItemRepository;
import org.imprime.ai.api.repo.db.OrderRepository;
import org.imprime.ai.api.repo.db.ProductRepository;
import org.imprime.ai.api.repo.db.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InAppNotificationComposerTest {

    private UserRepository userRepository;
    private CompanyRepository companyRepository;
    private OrderRepository orderRepository;
    private ChatRepository chatRepository;
    private ChatActiveViewCache activeViewCache;
    private InAppNotificationComposer composer;

    private User buyer;
    private User maker;
    private Company company;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        companyRepository = mock(CompanyRepository.class);
        orderRepository = mock(OrderRepository.class);
        chatRepository = mock(ChatRepository.class);
        activeViewCache = mock(ChatActiveViewCache.class);
        composer = new InAppNotificationComposer(
                userRepository,
                companyRepository,
                orderRepository,
                mock(OrderItemRepository.class),
                mock(ProductRepository.class),
                mock(Model3DRepository.class),
                chatRepository,
                activeViewCache
        );

        buyer = user(1L, "buyer-guid", "Ana", null);
        maker = user(2L, "maker-guid", "Bruno", 10L);
        company = new Company();
        company.setId(10L);
        company.setGuid("company-guid");
        company.setName("Estúdio 3D");
        company.setOwnerId(2L);

        when(userRepository.findById(1L)).thenReturn(Optional.of(buyer));
        when(userRepository.findById(2L)).thenReturn(Optional.of(maker));
        when(userRepository.findUserByGuid("buyer-guid")).thenReturn(Optional.of(buyer));
        when(userRepository.findUserByGuid("maker-guid")).thenReturn(Optional.of(maker));
        when(userRepository.findAllByCompanyId(10L)).thenReturn(List.of(maker));
        when(companyRepository.findById(10L)).thenReturn(Optional.of(company));
        when(companyRepository.findByGuid("company-guid")).thenReturn(Optional.of(company));
    }

    private static User user(Long id, String guid, String firstName, Long companyId) {
        User u = new User();
        u.setId(id);
        u.setGuid(guid);
        u.setFirstName(firstName);
        u.setLastName("Silva");
        u.setCompanyId(companyId);
        u.setStatus(StatusCd.ACTIVE);
        return u;
    }

    private Order order() {
        Order order = new Order();
        order.setId(100L);
        order.setGuid("ord-guid");
        order.setOrderCode("PED-0001");
        order.setBuyerId(1L);
        order.setVendorId(10L);
        order.setTrackingCode("BR123");
        when(orderRepository.findOrderByGuid("ord-guid")).thenReturn(Optional.of(order));
        return order;
    }

    @Test
    void chatMessageNotifiesOtherMembersGroupedByChatUsingStudioName() {
        UUID chatId = UUID.randomUUID();
        Chat chat = new Chat();
        chat.setChatId(chatId);
        chat.setClientGuid("buyer-guid");
        chat.setCompanyGuid("company-guid");
        chat.setOrderGuid("ord-guid");
        when(chatRepository.findById(chatId)).thenReturn(Optional.of(chat));

        List<NotificationDraft> drafts = composer.forChatMessage(new ChatMessageRecordedEvent(
                chatId, "maker-guid", MessageType.MESSAGE, List.of("buyer-guid", "maker-guid"),
                "msg-1", "Olá!   Sua peça fica pronta amanhã."));

        assertEquals(1, drafts.size());
        NotificationDraft draft = drafts.getFirst();
        assertEquals(1L, draft.recipientUserId());
        assertEquals(NotificationType.CHAT_MESSAGE_RECEIVED, draft.type());
        assertEquals(NotificationAudience.BUYER, draft.resolvedAudience());
        assertEquals("Nova mensagem de Estúdio 3D", draft.title());
        assertEquals("Olá! Sua peça fica pronta amanhã.", draft.body());
        assertEquals("/chat/" + chatId, draft.actionPath());
        assertEquals("chat:" + chatId, draft.groupKey());
    }

    @Test
    void chatMessageSkipsRecipientCurrentlyViewingAndSystemMessages() {
        UUID chatId = UUID.randomUUID();
        Chat chat = new Chat();
        chat.setChatId(chatId);
        chat.setClientGuid("buyer-guid");
        chat.setCompanyGuid("company-guid");
        when(chatRepository.findById(chatId)).thenReturn(Optional.of(chat));
        when(activeViewCache.isViewing("buyer-guid", chatId)).thenReturn(true);

        assertTrue(composer.forChatMessage(new ChatMessageRecordedEvent(
                chatId, "maker-guid", MessageType.MESSAGE, List.of("buyer-guid", "maker-guid"))).isEmpty());
        assertTrue(composer.forChatMessage(new ChatMessageRecordedEvent(
                chatId, "maker-guid", MessageType.SYSTEM, List.of("buyer-guid"))).isEmpty());
    }

    @Test
    void offerNotifiesEvenWhenViewingAndIsNotGrouped() {
        UUID chatId = UUID.randomUUID();
        Chat chat = new Chat();
        chat.setChatId(chatId);
        chat.setClientGuid("buyer-guid");
        chat.setCompanyGuid("company-guid");
        when(chatRepository.findById(chatId)).thenReturn(Optional.of(chat));
        when(activeViewCache.isViewing("buyer-guid", chatId)).thenReturn(true);

        List<NotificationDraft> drafts = composer.forChatMessage(new ChatMessageRecordedEvent(
                chatId, "maker-guid", MessageType.OFFER, List.of("buyer-guid", "maker-guid"), "msg-9", "150.00"));

        assertEquals(1, drafts.size());
        assertEquals(NotificationType.CHAT_OFFER_RECEIVED, drafts.getFirst().type());
        assertNull(drafts.getFirst().groupKey());
        assertEquals("chat-offer:" + chatId + ":msg-9", drafts.getFirst().dedupeKey());
    }

    @Test
    void inTransitNotifiesBuyerWithTrackingCode() {
        order();
        List<NotificationDraft> drafts = composer.forOrderStatusChanged(new OrderStatusChangedNotificationEvent(
                100L, "ord-guid", OrderStatusCd.READY_TO_SHIP, OrderStatusCd.IN_TRANSIT, null, 55L));

        assertEquals(1, drafts.size());
        NotificationDraft draft = drafts.getFirst();
        assertEquals(1L, draft.recipientUserId());
        assertEquals("Pedido PED-0001 a caminho", draft.title());
        assertTrue(draft.body().contains("BR123"));
        assertEquals("/profile?tab=purchases&orderGuid=ord-guid", draft.actionPath());
        assertEquals("order-status:ord-guid:IN_TRANSIT:55:buyer", draft.dedupeKey());
    }

    @Test
    void deliveredNotifiesBuyerAndMaker() {
        order();
        List<NotificationDraft> drafts = composer.forOrderStatusChanged(new OrderStatusChangedNotificationEvent(
                100L, "ord-guid", OrderStatusCd.IN_TRANSIT, OrderStatusCd.COMPLETED, null, 56L));

        assertEquals(2, drafts.size());
        assertEquals(NotificationType.ORDER_DELIVERED, drafts.get(0).type());
        assertEquals(NotificationType.ORDER_DELIVERED_MAKER, drafts.get(1).type());
        assertEquals(2L, drafts.get(1).recipientUserId());
        assertEquals("/sales-history?order=ord-guid", drafts.get(1).actionPath());
    }

    @Test
    void digitalPurchaseCompletionDoesNotDuplicatePurchaseNotification() {
        order();
        assertTrue(composer.forOrderStatusChanged(new OrderStatusChangedNotificationEvent(
                100L, "ord-guid", OrderStatusCd.CONFIRMED, OrderStatusCd.COMPLETED, null, 57L)).isEmpty());
    }

    @Test
    void payoutRequestedIsSelfInitiatedAndSkipped() {
        assertTrue(composer.forPayout(new PayoutNotificationEvent(
                "pay-1", "MAKER", 10L, null, "REQUESTED", BigDecimal.TEN, null, null, null)).isEmpty());

        List<NotificationDraft> drafts = composer.forPayout(new PayoutNotificationEvent(
                "pay-1", "MAKER", 10L, null, "COMPLETED", new BigDecimal("320.50"), null, null, null));
        assertEquals(1, drafts.size());
        assertEquals("/dashboard?tab=finances", drafts.getFirst().actionPath());
        assertEquals("payout:pay-1:COMPLETED", drafts.getFirst().dedupeKey());
    }

    @Test
    void supportTicketOpenedByUserIsSkippedButUpdatesNotify() {
        assertTrue(composer.forSupportTicket(new SupportTicketNotificationEvent(
                "tkt-1", "SUP-1", 1L, "Ajuda", "ORDER", "OPEN", false, "OPENED", null, null)).isEmpty());

        List<NotificationDraft> drafts = composer.forSupportTicket(new SupportTicketNotificationEvent(
                "tkt-1", "SUP-1", 1L, "Ajuda", "DISPUTE", "IN_REVIEW", true, "UPDATED", null, null));
        assertEquals(1, drafts.size());
        assertEquals("Atualização na disputa SUP-1", drafts.getFirst().title());
        assertEquals("/profile/protocols/tkt-1", drafts.getFirst().actionPath());
    }

    @Test
    void lowStockNotifiesStudioUsers() {
        List<NotificationDraft> drafts = composer.forFilamentLowStock(new FilamentLowStockNotificationEvent(
                "fil-1", 10L, "PLA Silk", "PLA", "Dourado", new BigDecimal("180.40"), new BigDecimal("250")));

        assertEquals(1, drafts.size());
        assertEquals(2L, drafts.getFirst().recipientUserId());
        assertEquals("Estoque baixo: PLA Silk (Dourado)", drafts.getFirst().title());
        assertTrue(drafts.getFirst().body().startsWith("Restam 180 g"));
        assertEquals("/dashboard?tab=inventory", drafts.getFirst().actionPath());
    }
}
