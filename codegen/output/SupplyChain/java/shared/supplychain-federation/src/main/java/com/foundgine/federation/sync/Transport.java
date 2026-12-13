package com.foundgine.federation.sync;

import java.time.Duration;
import java.util.List;

/**
 * Event transport port: one topic per publishing service, message key {@code <tenant>:<aggregate id>} (one aggregate's events stay
 * ordered on one partition), consumer groups with committed offsets, at-least-once delivery. The host supplies the Kafka adapter
 * (a kafka-clients producer and consumer); {@link MemoryTransport} serves tests and demos.
 */
public interface Transport {
    void ensureTopics(List<TopicSpec> topics);

    void publish(String topic, String key, byte[] value);

    /** Blocks until every published message is delivered; throws {@link DeliveryException} on a failed delivery. */
    void flush();

    TransportConsumer consumer(String group, List<String> topics);

    interface TransportConsumer extends AutoCloseable {
        /** The next message, or null when there is none within the timeout. */
        Message poll(Duration timeout);

        void commit(Message message);

        @Override
        void close();
    }
}
