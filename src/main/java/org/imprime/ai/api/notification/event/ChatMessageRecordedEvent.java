package org.imprime.ai.api.notification.event;

import org.imprime.ai.api.model.enums.MessageType;

import java.util.List;
import java.util.UUID;

/**
 * @param messageGuid    identificador da mensagem persistida (pode ser nulo em fluxos legados)
 * @param contentPreview conteúdo bruto da mensagem (texto ou valor da oferta) para pré-visualização
 */
public record ChatMessageRecordedEvent(
        UUID chatId,
        String senderGuid,
        MessageType messageType,
        List<String> recipientGuids,
        String messageGuid,
        String contentPreview
) {
    public ChatMessageRecordedEvent(UUID chatId, String senderGuid, MessageType messageType, List<String> recipientGuids) {
        this(chatId, senderGuid, messageType, recipientGuids, null, null);
    }
}
