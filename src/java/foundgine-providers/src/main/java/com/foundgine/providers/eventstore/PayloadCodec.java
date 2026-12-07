package com.foundgine.providers.eventstore;

/** Caller-supplied, reflection-free payload serializer. */
public interface PayloadCodec<T> {
    String toJson(T payload);
    T fromJson(String json);
}
