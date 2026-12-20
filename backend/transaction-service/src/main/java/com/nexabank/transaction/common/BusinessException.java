package com.nexabank.transaction.common;

import org.springframework.http.HttpStatus;

/** A business-rule violation that maps directly to an HTTP problem response. */
public class BusinessException extends RuntimeException {

    private final HttpStatus status;

    public BusinessException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
