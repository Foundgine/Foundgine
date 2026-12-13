package com.foundgine.federation.sync;

/** A message that can never be processed (poison): dead-lettered without retries. */
public final class InvalidEventException extends RuntimeException {
    public InvalidEventException(String message) { super(message); }
}
