package com.foundgine.federation.sync;

/** A published message was not delivered. */
public final class DeliveryException extends RuntimeException {
    public DeliveryException(String message) { super(message); }
}
