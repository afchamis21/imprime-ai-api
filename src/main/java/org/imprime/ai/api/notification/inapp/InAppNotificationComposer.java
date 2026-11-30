package org.imprime.ai.api.notification.inapp;

import lombok.RequiredArgsConstructor;
import org.imprime.ai.api.model.Chat;
import org.imprime.ai.api.model.Company;
import org.imprime.ai.api.model.Model3D;
import org.imprime.ai.api.model.Order;
import org.imprime.ai.api.model.OrderItem;
import org.imprime.ai.api.model.Product;
import org.imprime.ai.api.model.User;
import org.imprime.ai.api.model.enums.MessageType;
import org.imprime.ai.api.model.enums.OrderStatusCd;
import org.imprime.ai.api.model.enums.StatusCd;
import org.imprime.ai.api.notification.chat.ChatActiveViewCache;
import org.imprime.ai.api.notification.event.ChatMessageRecordedEvent;
import org.imprime.ai.api.notification.event.ChatOfferDeclinedNotificationEvent;
import org.imprime.ai.api.notification.event.FilamentLowStockNotificationEvent;
import org.imprime.ai.api.notification.event.ModerationNotificationEvent;
import org.imprime.ai.api.notification.event.OrderPurchasedNotificationEvent;
import org.imprime.ai.api.notification.event.OrderStatusChangedNotificationEvent;
import org.imprime.ai.api.notification.event.PayoutNotificationEvent;
import org.imprime.ai.api.notification.event.QuoteAcceptedNotificationEvent;
import org.imprime.ai.api.notification.event.RefundDecisionNotificationEvent;
import org.imprime.ai.api.notification.event.ReviewActivityNotificationEvent;
import org.imprime.ai.api.notification.event.SupportTicketNotificationEvent;
import org.imprime.ai.api.notification.template.NotificationFormatting;
import org.imprime.ai.api.repo.db.ChatRepository;
import org.imprime.ai.api.repo.db.CompanyRepository;
import org.imprime.ai.api.repo.db.Model3DRepository;
import org.imprime.ai.api.repo.db.OrderItemRepository;
import org.imprime.ai.api.repo.db.OrderRepository;
import org.imprime.ai.api.repo.db.ProductRepository;
import org.imprime.ai.api.repo.db.UserRepository;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Converte eventos de domínio em notificações in-app (título curto, rota de redirecionamento e metadados).
 * Executado após o commit do fluxo de origem, em transação somente-leitura própria.
 */
@Component
@RequiredArgsConstructor
public class InAppNotificationComposer {
    public static final String ENTITY_CHAT = "CHAT";
    public static final String ENTITY_ORDER = "ORDER";
    public static final String ENTITY_REVIEW = "REVIEW";
    public static final String ENTITY_REFUND = "REFUND";
    public static final String ENTITY_PAYOUT = "PAYOUT";
    public static final String ENTITY_TICKET = "TICKET";
    public static final String ENTITY_MODERATION = "MODERATION";
    public static final String ENTITY_FILAMENT = "FILAMENT";

    private static final int PREVIEW_MAX = 140;

    private final UserRepository userRepository;
    private final CompanyRepository companyRepository;
    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final ProductRepository productRepository;
    private final Model3DRepository model3DRepository;
    private final ChatRepository chatRepository;
    private final ChatActiveViewCache activeViewCache;

    // ── Chat ─────────────────────────────────────────────────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forChatMessage(ChatMessageRecordedEvent event) {
        if (event == null || event.chatId() == null || event.messageType() == null
                || MessageType.SYSTEM.equals(event.messageType())
                || event.recipientGuids() == null || event.recipientGuids().isEmpty()) {
            return List.of();
        }
        Chat chat = chatRepository.findById(event.chatId()).orElse(null);
        if (chat == null) {
            return List.of();
        }
        User sender = event.senderGuid() != null ? userRepository.findUserByGuid(event.senderGuid()).orElse(null) : null;
        Company company = chat.getCompanyGuid() != null ? companyRepository.findByGuid(chat.getCompanyGuid()).orElse(null) : null;
        String senderName = displayName(sender, company);
        String chatId = event.chatId().toString();
        String actionPath = "/chat/" + chatId;
        boolean isOffer = MessageType.OFFER.equals(event.messageType());

        List<NotificationDraft> drafts = new ArrayList<>();
        for (String recipientGuid : new LinkedHashSet<>(event.recipientGuids())) {
            if (recipientGuid == null || recipientGuid.equals(event.senderGuid())) {
                continue;
            }
            // Quem está com o chat aberto já está vendo a mensagem em tempo real.
            if (!isOffer && activeViewCache != null && activeViewCache.isViewing(recipientGuid, event.chatId())) {
                continue;
            }
            User recipient = activeUserByGuid(recipientGuid);
            if (recipient == null) {
                continue;
            }
            NotificationAudience audience = Objects.equals(recipientGuid, chat.getClientGuid())
                    ? NotificationAudience.BUYER
                    : NotificationAudience.MAKER;

            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("chatId", chatId);
            metadata.put("orderGuid", chat.getOrderGuid());
            metadata.put("senderName", senderName);
            metadata.put("messageType", event.messageType().name());

            if (isOffer) {
                BigDecimal amount = parseAmount(event.contentPreview());
                String amountFormatted = amount != null ? NotificationFormatting.formatBrl(amount) : null;
                metadata.put("amount", amount);
                drafts.add(NotificationDraft.builder()
                        .recipientUserId(recipient.getId())
                        .recipientGuid(recipient.getGuid())
                        .type(NotificationType.CHAT_OFFER_RECEIVED)
                        .audience(audience)
                        .title("Nova proposta de " + senderName)
                        .body(amountFormatted != null
                                ? "Proposta de " + amountFormatted + ". Toque para revisar e responder."
                                : "Toque para revisar e responder.")
                        .actionPath(actionPath)
                        .entityType(ENTITY_CHAT)
                        .entityGuid(chatId)
                        .actorUserId(sender != null ? sender.getId() : null)
                        .metadata(metadata)
                        .dedupeKey("chat-offer:" + chatId + ":" + keyOrRandom(event.messageGuid()))
                        .build());
            } else {
                drafts.add(NotificationDraft.builder()
                        .recipientUserId(recipient.getId())
                        .recipientGuid(recipient.getGuid())
                        .type(NotificationType.CHAT_MESSAGE_RECEIVED)
                        .audience(audience)
                        .title("Nova mensagem de " + senderName)
                        .body(messagePreview(event))
                        .actionPath(actionPath)
                        .entityType(ENTITY_CHAT)
                        .entityGuid(chatId)
                        .actorUserId(sender != null ? sender.getId() : null)
                        .metadata(metadata)
                        .dedupeKey("chat-msg:" + chatId + ":" + keyOrRandom(event.messageGuid()))
                        .groupKey("chat:" + chatId)
                        .build());
            }
        }
        return drafts;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forOfferDeclined(ChatOfferDeclinedNotificationEvent event) {
        if (event == null || event.chatId() == null || event.memberGuids() == null) {
            return List.of();
        }
        Chat chat = chatRepository.findById(event.chatId()).orElse(null);
        User decliner = event.declinedByUserGuid() != null
                ? userRepository.findUserByGuid(event.declinedByUserGuid()).orElse(null)
                : null;
        Company company = chat != null && chat.getCompanyGuid() != null
                ? companyRepository.findByGuid(chat.getCompanyGuid()).orElse(null)
                : null;
        String declinerName = displayName(decliner, company);
        String chatId = event.chatId().toString();
        String amount = event.offerAmount() != null ? NotificationFormatting.formatBrl(event.offerAmount()) : null;
        String body = (amount != null ? "A proposta de " + amount + " foi recusada." : "A proposta foi recusada.")
                + (event.reason() != null ? " Motivo: " + event.reason() : "");
        String eventKey = UUID.randomUUID().toString();

        List<NotificationDraft> drafts = new ArrayList<>();
        for (String guid : new LinkedHashSet<>(event.memberGuids())) {
            if (guid == null || guid.equals(event.declinedByUserGuid())) {
                continue;
            }
            User recipient = activeUserByGuid(guid);
            if (recipient == null) {
                continue;
            }
            drafts.add(NotificationDraft.builder()
                    .recipientUserId(recipient.getId())
                    .recipientGuid(recipient.getGuid())
                    .type(NotificationType.CHAT_OFFER_DECLINED)
                    .audience(chat != null && Objects.equals(guid, chat.getClientGuid())
                            ? NotificationAudience.BUYER
                            : NotificationAudience.MAKER)
                    .title(declinerName + " recusou a proposta")
                    .body(body)
                    .actionPath("/chat/" + chatId)
                    .entityType(ENTITY_CHAT)
                    .entityGuid(chatId)
                    .actorUserId(decliner != null ? decliner.getId() : null)
                    .metadata(meta("chatId", chatId, "orderGuid", event.orderGuid(), "amount", event.offerAmount()))
                    .dedupeKey("chat-offer-declined:" + chatId + ":" + eventKey)
                    .build());
        }
        return drafts;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forQuoteAccepted(QuoteAcceptedNotificationEvent event) {
        if (event == null || event.chatId() == null) {
            return List.of();
        }
        Order order = event.orderGuid() != null ? orderRepository.findOrderByGuid(event.orderGuid()).orElse(null) : null;
        String orderCode = resolveOrderCode(order, event.orderGuid());
        User accepter = event.acceptedByUserGuid() != null
                ? userRepository.findUserByGuid(event.acceptedByUserGuid()).orElse(null)
                : null;
        Company company = event.companyGuid() != null ? companyRepository.findByGuid(event.companyGuid()).orElse(null) : null;
        String accepterName = displayName(accepter, company);
        String amount = event.offerAmount() != null ? NotificationFormatting.formatBrl(event.offerAmount()) : null;
        String chatId = event.chatId().toString();

        Map<Long, RecipientRef> recipients = new LinkedHashMap<>();
        User buyer = event.clientGuid() != null ? activeUserByGuid(event.clientGuid()) : null;
        if (buyer != null) {
            recipients.put(buyer.getId(), new RecipientRef(buyer, NotificationAudience.BUYER));
        }
        if (company != null) {
            for (User maker : makerUsers(company.getId())) {
                recipients.putIfAbsent(maker.getId(), new RecipientRef(maker, NotificationAudience.MAKER));
            }
        }

        List<NotificationDraft> drafts = new ArrayList<>();
        for (RecipientRef ref : recipients.values()) {
            if (Objects.equals(ref.user().getGuid(), event.acceptedByUserGuid())) {
                continue;
            }
            drafts.add(NotificationDraft.builder()
                    .recipientUserId(ref.user().getId())
                    .recipientGuid(ref.user().getGuid())
                    .type(NotificationType.QUOTE_ACCEPTED)
                    .audience(ref.audience())
                    .title("Proposta aceita no pedido " + orderCode)
                    .body((amount != null ? "A proposta de " + amount : "A proposta") + " foi aceita por " + accepterName + ".")
                    .actionPath("/chat/" + chatId)
                    .entityType(ENTITY_CHAT)
                    .entityGuid(chatId)
                    .actorUserId(accepter != null ? accepter.getId() : null)
                    .metadata(meta("chatId", chatId, "orderGuid", event.orderGuid(), "orderCode", orderCode,
                            "amount", event.offerAmount()))
                    .dedupeKey("quote-accepted:" + event.orderGuid() + ":" + chatId)
                    .build());
        }
        return drafts;
    }

    // ── Pedidos ──────────────────────────────────────────────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forOrderPurchased(OrderPurchasedNotificationEvent event) {
        if (event == null || event.orderGuid() == null) {
            return List.of();
        }
        Order order = orderRepository.findOrderByGuid(event.orderGuid()).orElse(null);
        if (order == null) {
            return List.of();
        }
        String orderCode = resolveOrderCode(order, order.getGuid());
        Company vendor = order.getVendorId() != null ? companyRepository.findById(order.getVendorId()).orElse(null) : null;
        User buyer = order.getBuyerId() != null ? activeUser(order.getBuyerId()) : null;
        String total = order.getOrderTotal() != null ? NotificationFormatting.formatBrl(order.getOrderTotal()) : null;

        List<NotificationDraft> drafts = new ArrayList<>();
        if (buyer != null) {
            drafts.add(NotificationDraft.builder()
                    .recipientUserId(buyer.getId())
                    .recipientGuid(buyer.getGuid())
                    .type(NotificationType.ORDER_PURCHASED)
                    .title(event.allDigital()
                            ? "Compra " + orderCode + " liberada para download"
                            : "Pedido " + orderCode + " confirmado")
                    .body(event.allDigital()
                            ? "Seus modelos 3D já estão disponíveis na sua conta."
                            : "Pagamento confirmado" + (vendor != null && vendor.getName() != null
                                    ? ". O estúdio " + vendor.getName() + " já foi avisado."
                                    : "."))
                    .actionPath(event.allDigital() ? "/profile?tab=models" : buyerOrderPath(order))
                    .entityType(ENTITY_ORDER)
                    .entityGuid(order.getGuid())
                    .metadata(orderMeta(order, orderCode, null))
                    .dedupeKey("order-purchased:" + order.getGuid() + ":buyer")
                    .build());
        }

        for (User seller : sellerUsers(order, vendor)) {
            if (buyer != null && Objects.equals(seller.getId(), buyer.getId())) {
                continue;
            }
            drafts.add(NotificationDraft.builder()
                    .recipientUserId(seller.getId())
                    .recipientGuid(seller.getGuid())
                    .type(NotificationType.ORDER_RECEIVED)
                    .title("Nova venda: pedido " + orderCode)
                    .body((buyer != null ? buyer.getFirstName() + " concluiu a compra" : "Compra concluída")
                            + (total != null ? " de " + total : "") + ".")
                    .actionPath(event.allDigital() ? "/profile" : makerOrderPath(order))
                    .entityType(ENTITY_ORDER)
                    .entityGuid(order.getGuid())
                    .actorUserId(buyer != null ? buyer.getId() : null)
                    .metadata(orderMeta(order, orderCode, null))
                    .dedupeKey("order-purchased:" + order.getGuid() + ":seller")
                    .build());
        }
        return drafts;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forOrderStatusChanged(OrderStatusChangedNotificationEvent event) {
        if (event == null || event.orderGuid() == null || event.newStatus() == null) {
            return List.of();
        }
        // Pedidos 100% digitais vão direto de CONFIRMED para COMPLETED: a notificação de compra já cobre.
        if (OrderStatusCd.COMPLETED.equals(event.newStatus())
                && OrderStatusCd.CONFIRMED.equals(event.previousStatus())) {
            return List.of();
        }
        Order order = orderRepository.findOrderByGuid(event.orderGuid()).orElse(null);
        if (order == null) {
            return List.of();
        }
        String orderCode = resolveOrderCode(order, order.getGuid());
        Company vendor = order.getVendorId() != null ? companyRepository.findById(order.getVendorId()).orElse(null) : null;
        String makerName = vendor != null && vendor.getName() != null ? vendor.getName() : "O estúdio";
        User buyer = order.getBuyerId() != null ? activeUser(order.getBuyerId()) : null;
        String statusKey = event.orderStatusId() != null ? String.valueOf(event.orderStatusId()) : UUID.randomUUID().toString();
        String dedupePrefix = "order-status:" + order.getGuid() + ":" + event.newStatus().name() + ":" + statusKey;
        Map<String, Object> metadata = orderMeta(order, orderCode, event.newStatus());

        List<NotificationDraft> drafts = new ArrayList<>();
        switch (event.newStatus()) {
            case IN_PRODUCTION -> addBuyer(drafts, buyer, order, NotificationType.ORDER_STATUS_CHANGED,
                    "Pedido " + orderCode + " em produção",
                    makerName + " iniciou a impressão 3D do seu pedido.",
                    metadata, dedupePrefix);
            case READY_TO_SHIP -> addBuyer(drafts, buyer, order, NotificationType.ORDER_STATUS_CHANGED,
                    "Pedido " + orderCode + " pronto para envio",
                    "Impressão concluída! A peça está sendo preparada para postagem.",
                    metadata, dedupePrefix);
            case IN_TRANSIT -> addBuyer(drafts, buyer, order, NotificationType.ORDER_STATUS_CHANGED,
                    "Pedido " + orderCode + " a caminho",
                    order.getTrackingCode() != null && !order.getTrackingCode().isBlank()
                            ? "Seu pedido foi postado. Código de rastreio: " + order.getTrackingCode() + "."
                            : "Seu pedido foi postado e está a caminho.",
                    metadata, dedupePrefix);
            case COMPLETED -> {
                addBuyer(drafts, buyer, order, NotificationType.ORDER_DELIVERED,
                        "Pedido " + orderCode + " entregue",
                        "Esperamos que tenha gostado! Conte como foi avaliando " + makerName + ".",
                        metadata, dedupePrefix);
                for (User maker : makerUsers(vendor)) {
                    drafts.add(NotificationDraft.builder()
                            .recipientUserId(maker.getId())
                            .recipientGuid(maker.getGuid())
                            .type(NotificationType.ORDER_DELIVERED_MAKER)
                            .title("Pedido " + orderCode + " entregue")
                            .body("A entrega foi confirmada. O valor seguirá para liberação no seu financeiro.")
                            .actionPath(makerOrderPath(order))
                            .entityType(ENTITY_ORDER)
                            .entityGuid(order.getGuid())
                            .metadata(metadata)
                            .dedupeKey(dedupePrefix + ":maker")
                            .build());
                }
            }
            case CANCELLED -> {
                String reason = order.getCancellationReason() != null && !order.getCancellationReason().isBlank()
                        ? " Motivo: " + order.getCancellationReason().trim()
                        : "";
                addBuyer(drafts, buyer, order, NotificationType.ORDER_CANCELLED,
                        "Pedido " + orderCode + " cancelado",
                        "O pedido foi cancelado." + reason,
                        metadata, dedupePrefix);
                for (User maker : makerUsers(vendor)) {
                    drafts.add(NotificationDraft.builder()
                            .recipientUserId(maker.getId())
                            .recipientGuid(maker.getGuid())
                            .type(NotificationType.ORDER_CANCELLED)
                            .audience(NotificationAudience.MAKER)
                            .title("Pedido " + orderCode + " cancelado")
                            .body("O pedido foi cancelado e removido da sua fila." + reason)
                            .actionPath(makerOrderPath(order))
                            .entityType(ENTITY_ORDER)
                            .entityGuid(order.getGuid())
                            .metadata(metadata)
                            .dedupeKey(dedupePrefix + ":maker")
                            .build());
                }
            }
            default -> {
                // CREATED/QUOTING/CONFIRMED/REFUNDED/ERROR possuem notificações dedicadas (compra, reembolso).
            }
        }
        return drafts;
    }

    // ── Financeiro ───────────────────────────────────────────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forRefundDecision(RefundDecisionNotificationEvent event) {
        if (event == null || event.refundGuid() == null) {
            return List.of();
        }
        Order order = event.orderId() != null ? orderRepository.findById(event.orderId()).orElse(null) : null;
        String orderCode = resolveOrderCode(order, null);
        String amount = event.amount() != null ? NotificationFormatting.formatBrl(event.amount()) : null;
        User buyer = event.requesterUserId() != null ? activeUser(event.requesterUserId()) : null;
        Map<String, Object> metadata = meta("refundGuid", event.refundGuid(), "orderCode", orderCode,
                "orderGuid", order != null ? order.getGuid() : null, "amount", event.amount(),
                "approved", event.approved());
        String buyerPath = order != null ? buyerOrderPath(order) : "/profile?tab=purchases";

        List<NotificationDraft> drafts = new ArrayList<>();
        if (event.approved()) {
            if (buyer != null) {
                drafts.add(NotificationDraft.builder()
                        .recipientUserId(buyer.getId())
                        .recipientGuid(buyer.getGuid())
                        .type(NotificationType.REFUND_APPROVED)
                        .audience(NotificationAudience.BUYER)
                        .title("Reembolso aprovado — " + orderCode)
                        .body(amount != null ? "O reembolso de " + amount + " foi processado." : "Seu reembolso foi processado.")
                        .actionPath(buyerPath)
                        .entityType(ENTITY_REFUND)
                        .entityGuid(event.refundGuid())
                        .metadata(metadata)
                        .dedupeKey("refund:" + event.refundGuid() + ":approved:buyer")
                        .build());
            }
            for (User maker : makerUsers(event.vendorCompanyId())) {
                drafts.add(NotificationDraft.builder()
                        .recipientUserId(maker.getId())
                        .recipientGuid(maker.getGuid())
                        .type(NotificationType.REFUND_APPROVED)
                        .audience(NotificationAudience.MAKER)
                        .title("Reembolso no pedido " + orderCode)
                        .body((amount != null ? "Um estorno de " + amount : "Um estorno")
                                + " foi aplicado após análise da moderação.")
                        .actionPath("/dashboard?tab=finances")
                        .entityType(ENTITY_REFUND)
                        .entityGuid(event.refundGuid())
                        .metadata(metadata)
                        .dedupeKey("refund:" + event.refundGuid() + ":approved:maker")
                        .build());
            }
        } else if (buyer != null) {
            drafts.add(NotificationDraft.builder()
                    .recipientUserId(buyer.getId())
                    .recipientGuid(buyer.getGuid())
                    .type(NotificationType.REFUND_REJECTED)
                    .title("Reembolso não aprovado — " + orderCode)
                    .body(event.reason() != null && !event.reason().isBlank()
                            ? "Parecer: " + event.reason().trim()
                            : "Confira o parecer na Central do Usuário.")
                    .actionPath(buyerPath)
                    .entityType(ENTITY_REFUND)
                    .entityGuid(event.refundGuid())
                    .metadata(metadata)
                    .dedupeKey("refund:" + event.refundGuid() + ":rejected:buyer")
                    .build());
        }
        return drafts;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forPayout(PayoutNotificationEvent event) {
        if (event == null || event.payoutGuid() == null || event.status() == null) {
            return List.of();
        }
        String status = event.status().toUpperCase(Locale.ROOT);
        String amount = event.amount() != null ? NotificationFormatting.formatBrl(event.amount()) : "seu saque";
        String title;
        String body;
        switch (status) {
            case "COMPLETED" -> {
                title = "Saque PIX concluído";
                body = "O repasse de " + amount + " foi transferido para sua chave PIX.";
            }
            case "FAILED" -> {
                title = "Não foi possível concluir seu saque";
                body = event.failureReason() != null && !event.failureReason().isBlank()
                        ? "Motivo: " + event.failureReason().trim()
                        : "Revise sua chave PIX e tente novamente.";
            }
            default -> {
                // REQUESTED é iniciado pelo próprio usuário: não gera notificação in-app.
                return List.of();
            }
        }

        boolean designer = "DESIGNER".equalsIgnoreCase(event.beneficiaryType());
        List<User> recipients;
        if (designer && event.designerUserId() != null) {
            User user = activeUser(event.designerUserId());
            recipients = user != null ? List.of(user) : List.of();
        } else {
            recipients = makerUsers(event.companyId());
        }

        List<NotificationDraft> drafts = new ArrayList<>();
        for (User user : recipients) {
            drafts.add(NotificationDraft.builder()
                    .recipientUserId(user.getId())
                    .recipientGuid(user.getGuid())
                    .type(NotificationType.PAYOUT_UPDATED)
                    .audience(designer ? NotificationAudience.ANY : NotificationAudience.MAKER)
                    .title(title)
                    .body(body)
                    .actionPath(designer ? "/profile" : "/dashboard?tab=finances")
                    .entityType(ENTITY_PAYOUT)
                    .entityGuid(event.payoutGuid())
                    .metadata(meta("payoutGuid", event.payoutGuid(), "status", status, "amount", event.amount()))
                    .dedupeKey("payout:" + event.payoutGuid() + ":" + status)
                    .build());
        }
        return drafts;
    }

    // ── Avaliações ───────────────────────────────────────────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forReviewActivity(ReviewActivityNotificationEvent event) {
        if (event == null || event.reviewGuid() == null || event.targetType() == null) {
            return List.of();
        }
        String targetType = event.targetType().toUpperCase(Locale.ROOT);
        String actorName = event.authorUserId() != null
                ? userRepository.findById(event.authorUserId()).map(User::getFirstName).orElse("Um usuário")
                : "Um usuário";

        String targetLabel;
        String targetPath;
        List<User> ownerRecipients = new ArrayList<>();
        switch (targetType) {
            case "MAKER" -> {
                Company company = event.targetId() != null ? companyRepository.findById(event.targetId()).orElse(null) : null;
                targetLabel = company != null && company.getName() != null ? company.getName() : "seu estúdio";
                targetPath = company != null && company.getSlug() != null ? "/maker/" + encode(company.getSlug()) : "/dashboard";
                ownerRecipients.addAll(makerUsers(company));
            }
            case "PRODUCT" -> {
                Product product = event.targetId() != null ? productRepository.findById(event.targetId()).orElse(null) : null;
                targetLabel = product != null && product.getName() != null ? product.getName() : "um produto";
                targetPath = product != null && product.getSlug() != null ? "/product/" + encode(product.getSlug()) : "/products";
                if (product != null) {
                    ownerRecipients.addAll(makerUsers(product.getCompanyId()));
                }
            }
            default -> {
                Model3D model = event.targetId() != null ? model3DRepository.findById(event.targetId()).orElse(null) : null;
                targetLabel = model != null && model.getName() != null ? model.getName() : "um modelo 3D";
                targetPath = model != null && model.getSlug() != null ? "/model/" + encode(model.getSlug()) : "/models";
                if (model != null && model.getAuthorUserId() != null) {
                    User author = activeUser(model.getAuthorUserId());
                    if (author != null) {
                        ownerRecipients.add(author);
                    }
                }
            }
        }

        Map<String, Object> metadata = meta("reviewGuid", event.reviewGuid(), "targetType", targetType,
                "targetLabel", targetLabel, "rating", event.rating(), "actorName", actorName);
        String excerpt = event.commentExcerpt() != null && !event.commentExcerpt().isBlank()
                ? "“" + NotificationFormatting.truncate(event.commentExcerpt().trim(), PREVIEW_MAX) + "”"
                : null;

        List<NotificationDraft> drafts = new ArrayList<>();
        if (event.isReply()) {
            if (event.reviewAuthorUserId() == null || Objects.equals(event.authorUserId(), event.reviewAuthorUserId())) {
                return List.of();
            }
            User reviewAuthor = activeUser(event.reviewAuthorUserId());
            if (reviewAuthor == null) {
                return List.of();
            }
            drafts.add(NotificationDraft.builder()
                    .recipientUserId(reviewAuthor.getId())
                    .recipientGuid(reviewAuthor.getGuid())
                    .type(NotificationType.REVIEW_REPLY_RECEIVED)
                    .title(actorName + " respondeu sua avaliação")
                    .body(excerpt != null ? excerpt : "Nova resposta em " + targetLabel + ".")
                    .actionPath(targetPath)
                    .entityType(ENTITY_REVIEW)
                    .entityGuid(event.reviewGuid())
                    .actorUserId(event.authorUserId())
                    .metadata(metadata)
                    .dedupeKey("review-reply:" + event.reviewGuid() + ":" + UUID.randomUUID())
                    .build());
            return drafts;
        }

        String stars = event.rating() != null ? event.rating() + "★ · " : "";
        for (User owner : ownerRecipients) {
            if (Objects.equals(owner.getId(), event.authorUserId())) {
                continue;
            }
            drafts.add(NotificationDraft.builder()
                    .recipientUserId(owner.getId())
                    .recipientGuid(owner.getGuid())
                    .type(NotificationType.REVIEW_RECEIVED)
                    .title("Nova avaliação em " + targetLabel)
                    .body(stars + (excerpt != null ? excerpt : actorName + " deixou uma avaliação."))
                    .actionPath(targetPath)
                    .entityType(ENTITY_REVIEW)
                    .entityGuid(event.reviewGuid())
                    .actorUserId(event.authorUserId())
                    .metadata(metadata)
                    .dedupeKey("review-new:" + event.reviewGuid())
                    .build());
        }
        return drafts;
    }

    // ── Suporte / disputas ───────────────────────────────────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forSupportTicket(SupportTicketNotificationEvent event) {
        if (event == null || event.ticketGuid() == null || event.userId() == null) {
            return List.of();
        }
        // A abertura é feita pelo próprio usuário; só notificamos respostas/atualizações do suporte.
        if ("OPENED".equalsIgnoreCase(event.action())) {
            return List.of();
        }
        User user = activeUser(event.userId());
        if (user == null) {
            return List.of();
        }
        String protocol = NotificationFormatting.safeText(event.protocolCode(), event.ticketGuid());
        String kind = event.isDispute() ? "disputa" : "protocolo";
        String body;
        if (event.replyExcerpt() != null && !event.replyExcerpt().isBlank()) {
            body = "Suporte: “" + NotificationFormatting.truncate(event.replyExcerpt().trim(), PREVIEW_MAX) + "”";
        } else {
            body = "Status: " + translateTicketStatus(event.ticketStatus()) + ".";
        }
        return List.of(NotificationDraft.builder()
                .recipientUserId(user.getId())
                .recipientGuid(user.getGuid())
                .type(NotificationType.SUPPORT_TICKET_UPDATED)
                .title("Atualização na " + kind + " " + protocol)
                .body(body)
                .actionPath("/profile/protocols/" + encode(event.ticketGuid()))
                .entityType(ENTITY_TICKET)
                .entityGuid(event.ticketGuid())
                .metadata(meta("protocol", protocol, "ticketStatus", event.ticketStatus(),
                        "isDispute", event.isDispute(), "action", event.action()))
                .dedupeKey("ticket:" + event.ticketGuid() + ":" + event.action() + ":" + UUID.randomUUID())
                .build());
    }

    // ── Moderação ────────────────────────────────────────────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forModeration(ModerationNotificationEvent event) {
        if (event == null || event.targetType() == null || event.action() == null) {
            return List.of();
        }
        String targetType = event.targetType().toUpperCase(Locale.ROOT);
        String action = event.action().toUpperCase(Locale.ROOT);
        String statusText = translateModerationAction(targetType, action);
        String reason = event.reason() != null && !event.reason().isBlank() ? " Motivo: " + event.reason().trim() : "";

        List<User> recipients;
        String title;
        String actionPath;
        NotificationAudience audience;
        switch (targetType) {
            case "MAKER" -> {
                // Inclui usuários inativos: suspensão do estúdio também precisa ser comunicada.
                recipients = event.companyId() != null ? allCompanyUsers(event.companyId()) : List.of();
                title = "Estúdio Maker: " + statusText;
                actionPath = "/dashboard";
                audience = NotificationAudience.MAKER;
            }
            case "MODEL" -> {
                User author = event.targetUserId() != null ? userRepository.findById(event.targetUserId()).orElse(null) : null;
                recipients = author != null ? List.of(author) : List.of();
                title = "Modelo " + NotificationFormatting.safeText(event.targetName(), "3D") + ": " + statusText;
                actionPath = "/dashboard?tab=files";
                audience = NotificationAudience.MAKER;
            }
            case "USER" -> {
                User target = event.targetUserId() != null ? userRepository.findById(event.targetUserId()).orElse(null) : null;
                recipients = target != null ? List.of(target) : List.of();
                title = "Aviso sobre sua conta: " + statusText;
                actionPath = "/profile";
                audience = NotificationAudience.ANY;
            }
            default -> {
                return List.of();
            }
        }

        String eventKey = UUID.randomUUID().toString();
        List<NotificationDraft> drafts = new ArrayList<>();
        for (User user : recipients) {
            if (user == null || user.getId() == null || StatusCd.DELETED.equals(user.getStatus())) {
                continue;
            }
            drafts.add(NotificationDraft.builder()
                    .recipientUserId(user.getId())
                    .recipientGuid(user.getGuid())
                    .type(NotificationType.MODERATION_DECISION)
                    .audience(audience)
                    .title(title)
                    .body(("Decisão da moderação: " + statusText + "." + reason).trim())
                    .actionPath(actionPath)
                    .entityType(ENTITY_MODERATION)
                    .entityGuid(event.targetGuid())
                    .metadata(meta("targetType", targetType, "action", action, "targetName", event.targetName()))
                    .dedupeKey("moderation:" + targetType + ":" + event.targetGuid() + ":" + action + ":" + eventKey)
                    .build());
        }
        return drafts;
    }

    // ── Estoque ──────────────────────────────────────────────────────────────

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public List<NotificationDraft> forFilamentLowStock(FilamentLowStockNotificationEvent event) {
        if (event == null || event.filamentGuid() == null || event.companyId() == null) {
            return List.of();
        }
        String label = NotificationFormatting.safeText(event.filamentName(), "Filamento")
                + (event.colorName() != null && !event.colorName().isBlank() ? " (" + event.colorName() + ")" : "");
        String remaining = event.stockGrams() != null
                ? event.stockGrams().setScale(0, java.math.RoundingMode.HALF_UP).toPlainString() + " g"
                : "pouco material";
        String eventKey = UUID.randomUUID().toString();

        List<NotificationDraft> drafts = new ArrayList<>();
        for (User maker : makerUsers(event.companyId())) {
            drafts.add(NotificationDraft.builder()
                    .recipientUserId(maker.getId())
                    .recipientGuid(maker.getGuid())
                    .type(NotificationType.FILAMENT_LOW_STOCK)
                    .title("Estoque baixo: " + label)
                    .body("Restam " + remaining + ". Reponha para não travar a fila de impressão.")
                    .actionPath("/dashboard?tab=inventory")
                    .entityType(ENTITY_FILAMENT)
                    .entityGuid(event.filamentGuid())
                    .metadata(meta("filamentGuid", event.filamentGuid(), "material", event.material(),
                            "stockGrams", event.stockGrams(), "thresholdGrams", event.thresholdGrams()))
                    .dedupeKey("filament-low:" + event.filamentGuid() + ":" + eventKey)
                    .build());
        }
        return drafts;
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private void addBuyer(
            List<NotificationDraft> drafts,
            @Nullable User buyer,
            Order order,
            NotificationType type,
            String title,
            String body,
            Map<String, Object> metadata,
            String dedupePrefix) {
        if (buyer == null) {
            return;
        }
        drafts.add(NotificationDraft.builder()
                .recipientUserId(buyer.getId())
                .recipientGuid(buyer.getGuid())
                .type(type)
                .audience(NotificationAudience.BUYER)
                .title(title)
                .body(body)
                .actionPath(buyerOrderPath(order))
                .entityType(ENTITY_ORDER)
                .entityGuid(order.getGuid())
                .metadata(metadata)
                .dedupeKey(dedupePrefix + ":buyer")
                .build());
    }

    private static String buyerOrderPath(Order order) {
        return "/profile?tab=purchases&orderGuid=" + encode(order.getGuid());
    }

    private static String makerOrderPath(Order order) {
        return "/sales-history?order=" + encode(order.getGuid());
    }

    private Map<String, Object> orderMeta(Order order, String orderCode, @Nullable OrderStatusCd status) {
        return meta("orderGuid", order.getGuid(), "orderCode", orderCode,
                "status", status != null ? status.name() : null,
                "total", order.getOrderTotal());
    }

    /** Usuários de um estúdio (ativos), com fallback para o dono da empresa. */
    private List<User> makerUsers(@Nullable Long companyId) {
        if (companyId == null) {
            return List.of();
        }
        return companyRepository.findById(companyId).map(this::makerUsers).orElse(List.of());
    }

    private List<User> makerUsers(@Nullable Company company) {
        if (company == null || company.getId() == null) {
            return List.of();
        }
        List<User> users = Optional.ofNullable(userRepository.findAllByCompanyId(company.getId()))
                .orElse(List.of())
                .stream()
                .filter(InAppNotificationComposer::isActive)
                .toList();
        if (!users.isEmpty()) {
            return users;
        }
        if (company.getOwnerId() != null) {
            return userRepository.findById(company.getOwnerId())
                    .filter(InAppNotificationComposer::isActive)
                    .map(List::of)
                    .orElse(List.of());
        }
        return List.of();
    }

    private List<User> allCompanyUsers(Long companyId) {
        List<User> users = Optional.ofNullable(userRepository.findAllByCompanyId(companyId)).orElse(List.of());
        if (!users.isEmpty()) {
            return users;
        }
        return companyRepository.findById(companyId)
                .map(Company::getOwnerId)
                .flatMap(userRepository::findById)
                .map(List::of)
                .orElse(List.of());
    }

    /** Vendedores de um pedido: usuários do estúdio + autores de modelos 3D vendidos. */
    private List<User> sellerUsers(Order order, @Nullable Company vendor) {
        Map<Long, User> sellers = new LinkedHashMap<>();
        for (User user : makerUsers(vendor)) {
            sellers.put(user.getId(), user);
        }
        if (order.getId() != null) {
            List<OrderItem> items = orderItemRepository.findAllByOrderIdAndStatusOrderByIdAsc(order.getId(), StatusCd.ACTIVE);
            Set<Long> modelIds = new LinkedHashSet<>();
            for (OrderItem item : items) {
                if (item.getModel3dId() != null) {
                    modelIds.add(item.getModel3dId());
                }
            }
            if (!modelIds.isEmpty()) {
                for (Model3D model : model3DRepository.findAllByIdIn(modelIds)) {
                    if (model.getAuthorUserId() != null && !sellers.containsKey(model.getAuthorUserId())) {
                        User author = activeUser(model.getAuthorUserId());
                        if (author != null) {
                            sellers.put(author.getId(), author);
                        }
                    }
                }
            }
        }
        return new ArrayList<>(sellers.values());
    }

    private @Nullable User activeUser(Long userId) {
        return userRepository.findById(userId).filter(InAppNotificationComposer::isActive).orElse(null);
    }

    private @Nullable User activeUserByGuid(String guid) {
        return userRepository.findUserByGuid(guid).filter(InAppNotificationComposer::isActive).orElse(null);
    }

    private static boolean isActive(@Nullable User user) {
        return user != null && user.getId() != null && StatusCd.ACTIVE.equals(user.getStatus());
    }

    /** Nome exibido do remetente: nome do estúdio quando quem age é o maker, senão o primeiro nome. */
    private static String displayName(@Nullable User user, @Nullable Company company) {
        if (user == null) {
            return company != null && company.getName() != null ? company.getName() : "Imprime AÍ";
        }
        if (company != null && company.getName() != null
                && (Objects.equals(user.getCompanyId(), company.getId()) || Objects.equals(user.getId(), company.getOwnerId()))) {
            return company.getName();
        }
        return NotificationFormatting.safeText(user.getFirstName(), "Usuário");
    }

    private static String messagePreview(ChatMessageRecordedEvent event) {
        if (MessageType.ATTACHMENT.equals(event.messageType())) {
            return "Enviou um anexo.";
        }
        String content = event.contentPreview();
        if (content == null || content.isBlank()) {
            return "Toque para ver a conversa.";
        }
        return NotificationFormatting.truncate(content.trim().replaceAll("\\s+", " "), PREVIEW_MAX);
    }

    private static @Nullable BigDecimal parseAmount(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(raw.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String keyOrRandom(@Nullable String key) {
        return key != null && !key.isBlank() ? key : UUID.randomUUID().toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static Map<String, Object> meta(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            Object value = keyValues[i + 1];
            if (value != null) {
                map.put(String.valueOf(keyValues[i]), value);
            }
        }
        return map;
    }

    static String resolveOrderCode(@Nullable Order order, @Nullable String fallbackGuid) {
        if (order != null && order.getOrderCode() != null && !order.getOrderCode().isBlank()) {
            return order.getOrderCode();
        }
        String guid = order != null && order.getGuid() != null ? order.getGuid() : fallbackGuid;
        if (guid == null || guid.isBlank()) {
            return order != null && order.getId() != null ? "PED-" + order.getId() : "PEDIDO";
        }
        String compact = guid.replace("-", "");
        String suffix = compact.length() >= 6 ? compact.substring(0, 6) : compact;
        return "PED-" + suffix.toUpperCase(Locale.ROOT);
    }

    private static String translateTicketStatus(@Nullable String raw) {
        if (raw == null) {
            return "atualizado";
        }
        return switch (raw.toUpperCase(Locale.ROOT)) {
            case "OPEN" -> "aberto";
            case "IN_REVIEW" -> "em análise";
            case "WAITING_USER" -> "aguardando sua resposta";
            case "RESOLVED" -> "resolvido";
            case "CLOSED" -> "encerrado";
            default -> raw.toLowerCase(Locale.ROOT);
        };
    }

    private static String translateModerationAction(String targetType, String action) {
        return switch (action) {
            case "APPROVED" -> "aprovado";
            case "REJECTED" -> "reprovado";
            case "SUSPENDED" -> "MAKER".equals(targetType) ? "suspenso temporariamente" : "conta suspensa";
            case "REACTIVATED" -> "reativado";
            case "TAKEDOWN_DMCA" -> "removido por notificação de propriedade intelectual";
            case "RESTORED" -> "restaurado";
            case "DELETED" -> "conta encerrada";
            default -> action.toLowerCase(Locale.ROOT);
        };
    }

    private record RecipientRef(User user, NotificationAudience audience) {
    }
}
