package com.oneforall.padobackend.exception;

/** Returned only after the expiration has been applied in the calling transaction. */
public class TransactionExpiredException extends ConflictException {
    public TransactionExpiredException() {
        super("Transaction has expired");
    }
}
