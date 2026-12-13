package com.foundgine.federation.sync;

/** One transport message: topic, partition, offset, key and value. */
public record Message(String topic, int partition, long offset, String key, byte[] value) {}
