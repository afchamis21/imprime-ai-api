package org.imprime.ai.api.service;

import org.imprime.ai.api.http.ServiceContext;
import org.imprime.ai.api.http.request.chat.SendMessageRequest;
import org.imprime.ai.api.http.request.chat.StartChatRequest;
import org.imprime.ai.api.model.Chat;
import org.imprime.ai.api.model.ChatMessage;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.OrderStatus;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.dto.MessageDTO;
import org.imprime.ai.api.model.enums.MessageType;
import org.imprime.ai.api.model.enums.OrderStatusCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.model.exception.ForbiddenException;
import org.imprime.ai.api.repo.db.ChatMessageRepository;
import org.imprime.ai.api.repo.db.ChatRepository;
import org.imprime.ai.api.websocket.chat.ChatEventToPublish;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChatModelThumbnailTest {
    private static final UUID CHAT_ID = UUID.randomUUID();
    private static final String ORDER_GUID = "order-guid";
    private static final String MAKER_GUID = "maker-guid";
    private static final String BUYER_GUID = "buyer-guid";
    private static final String INTRO = "Olá! Gostaria de cotar a impressão 3D deste modelo.";

    @Mock private OrderService orderService;
    @Mock private CompanyService companyService;
    @Mock private OrderStatusService orderStatusService;
    @Mock private ChatRepository chats;
    @Mock private ChatMessageRepository messages;
    @Mock private ApplicationEventPublisher events;
    @Mock private MakerOrderComplianceService compliance;
    @Mock private ModelThumbnailService thumbnails;
    @InjectMocks private ChatService service;

    private final User buyer = new User();
    private final Order order = new Order();
    private final Chat chat = new Chat();

    @BeforeEach
    void setup() {
        buyer.setId(5L);
        buyer.setGuid(BUYER_GUID);
        ServiceContext.getContext().setUser(buyer);

        order.setId(7L);
        order.setGuid(ORDER_GUID);
        order.setBuyerId(buyer.getId());

        chat.setChatId(CHAT_ID);
        chat.setOrderGuid(ORDER_GUID);
        chat.setClientGuid(BUYER_GUID);
        chat.setCompanyGuid(MAKER_GUID);
    }

    @AfterEach
    void cleanup() {
        ServiceContext.clear();
    }

    @Test
    void aQuotePublishesTheIntroductionAndThumbnailAsSeparateMessages() {
        stubQuote();
        when(chats.saveAndFlush(any(Chat.class))).thenReturn(chat);
        when(orderService.findFirstThumbnailFileId(order.getId())).thenReturn(Optional.of(19L));

        service.start(request());

        ArgumentCaptor<ChatMessage> messagesCaptor = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messages, times(2)).save(messagesCaptor.capture());
        List<ChatMessage> saved = messagesCaptor.getAllValues();
        assertEquals(INTRO, saved.get(0).getContent());
        assertNull(saved.get(0).getThumbnailOrderFileId());
        assertEquals("", saved.get(1).getContent());
        assertEquals(19L, saved.get(1).getThumbnailOrderFileId());
        ArgumentCaptor<ChatEventToPublish> event = ArgumentCaptor.forClass(ChatEventToPublish.class);
        verify(events, times(2)).publishEvent(event.capture());
        MessageDTO introduction = (MessageDTO) event.getAllValues().get(0).event().getData();
        MessageDTO image = (MessageDTO) event.getAllValues().get(1).event().getData();
        assertEquals(INTRO, introduction.content());
        assertFalse(introduction.hasModelThumbnail());
        assertEquals("", image.content());
        assertTrue(image.hasModelThumbnail());
    }

    @Test
    void aThumbnailWithoutTextCreatesOnlyOneMessage() {
        stubQuote();
        when(chats.saveAndFlush(any(Chat.class))).thenReturn(chat);
        when(orderService.findFirstThumbnailFileId(order.getId())).thenReturn(Optional.of(19L));

        service.start(new StartChatRequest(new SendMessageRequest("", MessageType.MESSAGE),
                MAKER_GUID, ORDER_GUID, true));

        ChatMessage image = savedMessage();
        assertEquals("", image.getContent());
        assertEquals(19L, image.getThumbnailOrderFileId());
    }

    @Test
    void anExistingConversationDoesNotAttachTheThumbnailAgain() {
        stubQuote();
        when(chats.findFirstByOrderGuidAndCompanyGuidAndStatusOrderByCreateDtDesc(
                ORDER_GUID, MAKER_GUID, StatusCd.ACTIVE)).thenReturn(Optional.of(chat));

        service.start(request());

        assertNull(savedMessage().getThumbnailOrderFileId());
        verify(orderService, never()).findFirstThumbnailFileId(order.getId());
    }

    @Test
    void aQuoteWithoutAThumbnailStillSendsTheIntroduction() {
        stubQuote();
        when(chats.saveAndFlush(any(Chat.class))).thenReturn(chat);

        service.start(request());

        ChatMessage saved = savedMessage();
        assertEquals(INTRO, saved.getContent());
        assertNull(saved.getThumbnailOrderFileId());
    }

    @Test
    void aRemovedDraftThumbnailIsNotAttachedToTheFirstMessage() {
        stubQuote();
        when(chats.saveAndFlush(any(Chat.class))).thenReturn(chat);

        service.start(new StartChatRequest(new SendMessageRequest(INTRO, MessageType.MESSAGE),
                MAKER_GUID, ORDER_GUID, false));

        assertEquals(INTRO, savedMessage().getContent());
        verify(orderService, never()).findFirstThumbnailFileId(order.getId());
    }

    @Test
    void onlyTheBuyerCanReadTheDraftPreview() {
        when(orderService.findByGuid(ORDER_GUID)).thenReturn(Optional.of(order));
        when(orderService.findFirstThumbnailFileId(order.getId())).thenReturn(Optional.of(19L));
        when(orderService.findThumbnailKey(order.getId(), 19L)).thenReturn(Optional.of("models/buyer/preview.png"));
        when(thumbnails.download("models/buyer/preview.png")).thenReturn(new byte[] {1, 2});

        assertArrayEquals(new byte[] {1, 2}, service.findDraftModelThumbnail(ORDER_GUID).orElseThrow());

        User outsider = new User();
        outsider.setId(99L);
        ServiceContext.getContext().setUser(outsider);
        assertThrows(ForbiddenException.class, () -> service.findDraftModelThumbnail(ORDER_GUID));
        verify(thumbnails).download("models/buyer/preview.png");
    }

    @Test
    void aParticipantCanReadOnlyTheThumbnailReferencedByTheMessageAndOrder() {
        ChatMessage message = new ChatMessage();
        message.setThumbnailOrderFileId(19L);
        when(chats.findById(CHAT_ID)).thenReturn(Optional.of(chat));
        when(chats.findAllMemberGuid(CHAT_ID)).thenReturn(List.of(BUYER_GUID));
        when(messages.findByGuidAndChatId("message-guid", CHAT_ID)).thenReturn(Optional.of(message));
        when(orderService.findByGuid(ORDER_GUID)).thenReturn(Optional.of(order));
        when(orderService.findThumbnailKey(order.getId(), 19L)).thenReturn(Optional.of("models/buyer/preview.png"));
        when(thumbnails.download("models/buyer/preview.png")).thenReturn(new byte[] {1, 2});

        assertArrayEquals(new byte[] {1, 2}, service.downloadMessageModelThumbnail(CHAT_ID, "message-guid"));
    }

    @Test
    void theMakerCanReadTheThumbnailWhileTheOrderIsStillAQuote() {
        User maker = new User();
        maker.setId(21L);
        maker.setGuid("maker-user");
        Company company = new Company();
        company.setId(22L);
        company.setStatus(StatusCd.ACTIVE);
        ServiceContext.getContext().setUser(maker);
        ChatMessage message = new ChatMessage();
        message.setThumbnailOrderFileId(19L);
        when(chats.findById(CHAT_ID)).thenReturn(Optional.of(chat));
        when(chats.findAllMemberGuid(CHAT_ID)).thenReturn(List.of(BUYER_GUID, maker.getGuid()));
        when(messages.findByGuidAndChatId("message-guid", CHAT_ID)).thenReturn(Optional.of(message));
        when(orderService.findByGuid(ORDER_GUID)).thenReturn(Optional.of(order));
        when(companyService.findByCompanyGuid(MAKER_GUID)).thenReturn(Optional.of(company));
        when(orderService.findThumbnailKey(order.getId(), 19L)).thenReturn(Optional.of("models/buyer/preview.png"));
        when(thumbnails.download("models/buyer/preview.png")).thenReturn(new byte[] {1, 2});

        assertArrayEquals(new byte[] {1, 2}, service.downloadMessageModelThumbnail(CHAT_ID, "message-guid"));
        verify(compliance).requireNoRefusal(order.getId(), company.getId());
    }

    @Test
    void aNonParticipantCannotReadTheImage() {
        when(chats.findById(CHAT_ID)).thenReturn(Optional.of(chat));
        when(chats.findAllMemberGuid(CHAT_ID)).thenReturn(List.of("someone-else"));

        assertThrows(ForbiddenException.class, () -> service.downloadMessageModelThumbnail(CHAT_ID, "message-guid"));
        verifyNoInteractions(messages, thumbnails);
    }

    private void stubQuote() {
        OrderStatus quoting = new OrderStatus();
        quoting.setStatusCd(OrderStatusCd.QUOTING);
        Company maker = new Company();
        maker.setGuid(MAKER_GUID);
        when(orderService.findByGuidForUpdate(ORDER_GUID)).thenReturn(Optional.of(order));
        when(orderStatusService.findLatest(order)).thenReturn(quoting);
        when(companyService.findByCompanyGuid(MAKER_GUID)).thenReturn(Optional.of(maker));
    }

    private StartChatRequest request() {
        return new StartChatRequest(new SendMessageRequest(INTRO, MessageType.MESSAGE), MAKER_GUID, ORDER_GUID);
    }

    private ChatMessage savedMessage() {
        ArgumentCaptor<ChatMessage> message = ArgumentCaptor.forClass(ChatMessage.class);
        verify(messages).save(message.capture());
        return message.getValue();
    }
}
