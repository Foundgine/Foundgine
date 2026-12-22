package com.foundgine.federation.stitching;

import com.foundgine.federation.sync.DeliveryException;
import com.foundgine.federation.sync.Message;
import com.foundgine.federation.sync.TopicSpec;
import com.foundgine.federation.sync.Transport;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;

/** Kafka adapter of the sync transport port: idempotent producer, manually committed consumer. */
public final class KafkaTransport implements Transport, AutoCloseable {
    private final String bootstrapServers;
    private final short replicationFactor;
    private KafkaProducer<String, byte[]> producer;
    private final AtomicReference<String> failure = new AtomicReference<>();

    public KafkaTransport(String bootstrapServers) { this(bootstrapServers, (short) 1); }

    public KafkaTransport(String bootstrapServers, short replicationFactor) {
        this.bootstrapServers = bootstrapServers;
        this.replicationFactor = replicationFactor;
    }

    private synchronized KafkaProducer<String, byte[]> producer() {
        if (producer == null) {
            var p = new Properties();
            p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
            p.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
            p.put(ProducerConfig.ACKS_CONFIG, "all");
            p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
            p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
            producer = new KafkaProducer<>(p);
        }
        return producer;
    }

    @Override
    public void ensureTopics(List<TopicSpec> topics) {
        var p = new Properties();
        p.put("bootstrap.servers", bootstrapServers);
        try (var admin = AdminClient.create(p)) {
            for (var topic : topics) {
                try {
                    admin.createTopics(List.of(new NewTopic(topic.name(), topic.partitions(), replicationFactor))).all().get();
                } catch (ExecutionException e) {
                    if (!(e.getCause() instanceof TopicExistsException)) throw new DeliveryException(String.valueOf(e.getCause()));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DeliveryException("interrupted while creating topics");
        }
    }

    @Override
    public void publish(String topic, String key, byte[] value) {
        producer().send(new ProducerRecord<>(topic, key, value), (metadata, error) -> {
            if (error != null) failure.set(error.getMessage());
        });
    }

    @Override
    public void flush() {
        producer().flush();
        var error = failure.getAndSet(null);
        if (error != null) throw new DeliveryException(error);
    }

    @Override
    public TransportConsumer consumer(String group, List<String> topics) {
        var p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        p.put(ConsumerConfig.GROUP_ID_CONFIG, group);
        p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        var consumer = new KafkaConsumer<String, byte[]>(p);
        consumer.subscribe(topics);
        return new KafkaConsumerAdapter(consumer);
    }

    @Override
    public synchronized void close() {
        if (producer != null) producer.close();
        producer = null;
    }

    private static final class KafkaConsumerAdapter implements TransportConsumer {
        private final KafkaConsumer<String, byte[]> consumer;
        private final ArrayDeque<ConsumerRecord<String, byte[]>> buffer = new ArrayDeque<>();

        KafkaConsumerAdapter(KafkaConsumer<String, byte[]> consumer) { this.consumer = consumer; }

        @Override
        public Message poll(Duration timeout) {
            if (buffer.isEmpty()) consumer.poll(timeout).forEach(buffer::add);
            var record = buffer.poll();
            if (record == null) return null;
            return new Message(record.topic(), record.partition(), record.offset(), record.key(),
                    record.value() == null ? new byte[0] : record.value());
        }

        @Override
        public void commit(Message message) {
            consumer.commitSync(Map.of(new TopicPartition(message.topic(), message.partition()),
                    new OffsetAndMetadata(message.offset() + 1)));
        }

        @Override
        public void close() { consumer.close(); }
    }
}
