package org.imprime.ai.api.model.exception;

import org.imprime.ai.api.model.enums.MessageCd;
import org.springframework.http.HttpStatus;

public class TooManyRequestsException extends HttpException {
    private static final HttpStatus httpStatus = HttpStatus.TOO_MANY_REQUESTS;

    public TooManyRequestsException(String message, MessageCd messageCd, String... params) {
        super(message, messageCd, httpStatus, params);
    }

    public TooManyRequestsException(MessageCd messageCd, String... params) {
        super(messageCd, httpStatus, params);
    }
}
