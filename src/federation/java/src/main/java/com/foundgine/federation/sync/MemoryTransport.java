package com.foundgine.federation.sync;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

/** Partitioned in-process log. Committed offsets survive a consumer restart (a new consumer of the same group resumes). */
public final class MemoryTransport implements Transport {
    private record Entry(String key, byte[] value) {}

    private final int partitions;
    private final Map<String, List<List<Entry>>> log = new LinkedHashMap<>();
    private final Map<String, Long> committed = new HashMap<>();

    public MemoryTransport(int partitions) { this.partitions = partitions; }

    private List<List<Entry>> partitions(String topic, Integer count) {
        return log.computeIfAbsent(topic, t -> {
            var list = new ArrayList<List<Entry>>();
            for (int i = 0; i < (count != null ? count : partitions); i++) list.add(new ArrayList<>());
            return list;
        });
    }

    /** CRC-32 (the zlib/IEEE polynomial), so a key lands on the same partition as in the Python and C# in-memory transports. */
    public static long crc32(byte[] bytes) {
        var crc = new CRC32();
        crc.update(bytes);
        return crc.getValue();
    }

    @Override
    public void ensureTopics(List<TopicSpec> topics) { for (var t : topics) partitions(t.name(), t.partitions()); }

    @Override
    public void publish(String topic, String key, byte[] value) {
        var parts = partitions(topic, null);
        int index = key == null ? 0 : (int) (crc32(key.getBytes(StandardCharsets.UTF_8)) % parts.size());
        parts.get(index).add(new Entry(key, value));
    }

    @Override
    public void flush() {}

    public List<Message> messages(String topic) {
        var result = new ArrayList<Message>();
        var parts = partitions(topic, null);
        for (int p = 0; p < parts.size(); p++)
            for (int o = 0; o < parts.get(p).size(); o++) result.add(new Message(topic, p, o, parts.get(p).get(o).key(), parts.get(p).get(o).value()));
        return result;
    }

    private static String offsetKey(String group, String topic, int partition) { return group + "\u0000" + topic + "\u0000" + partition; }

    @Override
    public TransportConsumer consumer(String group, List<String> topics) {
        return new TransportConsumer() {
            private final Map<String, Long> position = new HashMap<>();

            @Override
            public Message poll(Duration timeout) {
                for (var topic : topics) {
                    var parts = log.getOrDefault(topic, List.of());
                    for (int p = 0; p < parts.size(); p++) {
                        var slot = topic + "\u0000" + p;
                        long pos = position.containsKey(slot) ? position.get(slot) : committed.getOrDefault(offsetKey(group, topic, p), 0L);
                        if (pos >= parts.get(p).size()) continue;
                        position.put(slot, pos + 1);
                        var entry = parts.get(p).get((int) pos);
                        return new Message(topic, p, pos, entry.key(), entry.value());
                    }
                }
                return null;
            }

            @Override
            public void commit(Message message) { committed.put(offsetKey(group, message.topic(), message.partition()), message.offset() + 1); }

            @Override
            public void close() { position.clear(); }
        };
    }
}
