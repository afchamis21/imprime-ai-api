package org.imprime.ai.api.service.payment;

import org.imprime.ai.api.model.enums.MessageCd;
import org.imprime.ai.api.model.exception.BadGatewayException;

class PaymentGatewayException extends BadGatewayException {
    private final boolean rejected;

    PaymentGatewayException() {
        this(false);
    }

    PaymentGatewayException(boolean rejected) {
        super(MessageCd.BAD_GATEWAY);
        this.rejected = rejected;
    }

    boolean rejected() {
        return rejected;
    }
}
