package org.imprime.ai.api.notification.inapp;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.function.Supplier;

/**
 * Canal in-app dos eventos de domínio. Roda em paralelo ao {@code DomainNotificationEventListener} (e-mail),
 * sempre após o commit e isolado de falhas para nunca afetar o fluxo de negócio.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InAppNotificationListener {
    private final InAppNotificationComposer composer;
    private final InAppNotificationService notificationService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onChatMessage(ChatMessageRecordedEvent event) {
        dispatchSafely("ChatMessage", () -> composer.forChatMessage(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOfferDeclined(ChatOfferDeclinedNotificationEvent event) {
        dispatchSafely("OfferDeclined", () -> composer.forOfferDeclined(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onQuoteAccepted(QuoteAcceptedNotificationEvent event) {
        dispatchSafely("QuoteAccepted", () -> composer.forQuoteAccepted(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOrderPurchased(OrderPurchasedNotificationEvent event) {
        dispatchSafely("OrderPurchased", () -> composer.forOrderPurchased(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOrderStatusChanged(OrderStatusChangedNotificationEvent event) {
        dispatchSafely("OrderStatusChanged", () -> composer.forOrderStatusChanged(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRefundDecision(RefundDecisionNotificationEvent event) {
        dispatchSafely("RefundDecision", () -> composer.forRefundDecision(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPayout(PayoutNotificationEvent event) {
        dispatchSafely("Payout", () -> composer.forPayout(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onReviewActivity(ReviewActivityNotificationEvent event) {
        dispatchSafely("ReviewActivity", () -> composer.forReviewActivity(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSupportTicket(SupportTicketNotificationEvent event) {
        dispatchSafely("SupportTicket", () -> composer.forSupportTicket(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onModeration(ModerationNotificationEvent event) {
        dispatchSafely("Moderation", () -> composer.forModeration(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFilamentLowStock(FilamentLowStockNotificationEvent event) {
        dispatchSafely("FilamentLowStock", () -> composer.forFilamentLowStock(event));
    }

    void dispatchSafely(String eventName, Supplier<List<NotificationDraft>> producer) {
        try {
            notificationService.dispatch(producer.get());
        } catch (Exception ex) {
            log.error("Erro ao gerar notificação in-app [{}]: {}", eventName, ex.getMessage(), ex);
        }
    }
}
