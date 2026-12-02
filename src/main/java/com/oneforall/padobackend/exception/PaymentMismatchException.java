package com.oneforall.padobackend.exception;

public class PaymentMismatchException extends ConflictException {
    public PaymentMismatchException(String message) {
        super(message);
    }
}
