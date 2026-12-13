namespace Foundgine.Federation.Sync;

public sealed record Message(string Topic, int Partition, long Offset, string? Key, byte[] Value);

public sealed class DeliveryException(string message) : Exception(message);

public sealed record TopicSpec(string Name, int Partitions);

/// <summary>
/// Event transport port: one topic per publishing service, message key <c>&lt;tenant&gt;:&lt;aggregate id&gt;</c> (one aggregate's events
/// stay ordered on one partition), consumer groups with committed offsets, at-least-once delivery. The host supplies the Kafka
/// adapter (a Confluent.Kafka producer and consumer); <see cref="MemoryTransport"/> serves tests and demos.
/// </summary>
public interface ITransport
{
    void EnsureTopics(IEnumerable<TopicSpec> topics);

    void Publish(string topic, string? key, byte[] value);

    /// <summary>Blocks until every published message is delivered; throws <see cref="DeliveryException"/> on a failed delivery.</summary>
    void Flush();

    ITransportConsumer Consumer(string group, IReadOnlyList<string> topics);
}

public interface ITransportConsumer : IDisposable
{
    Message? Poll(TimeSpan timeout);

    void Commit(Message message);
}

/// <summary>Partitioned in-process log. Committed offsets survive a consumer restart (a new consumer of the same group resumes).</summary>
public sealed class MemoryTransport(int partitions = 3) : ITransport
{
    private static readonly uint[] Crc = BuildTable();
    private readonly Dictionary<string, List<List<(string? Key, byte[] Value)>>> log = new(StringComparer.Ordinal);
    private readonly Dictionary<(string Group, string Topic, int Partition), long> committed = [];

    private static uint[] BuildTable()
    {
        var table = new uint[256];
        for (uint i = 0; i < 256; i++)
        {
            var c = i;
            for (var k = 0; k < 8; k++) c = (c & 1) != 0 ? 0xEDB88320u ^ (c >> 1) : c >> 1;
            table[i] = c;
        }
        return table;
    }

    /// <summary>CRC-32 (the zlib/IEEE polynomial), so a key lands on the same partition as in the Python in-memory transport.</summary>
    public static uint Crc32(ReadOnlySpan<byte> bytes)
    {
        var crc = 0xFFFFFFFFu;
        foreach (var b in bytes) crc = Crc[(crc ^ b) & 0xFF] ^ (crc >> 8);
        return crc ^ 0xFFFFFFFFu;
    }

    private List<List<(string? Key, byte[] Value)>> Partitions(string topic, int? count = null)
    {
        if (!log.TryGetValue(topic, out var list))
            log[topic] = list = Enumerable.Range(0, count ?? partitions).Select(_ => new List<(string?, byte[])>()).ToList();
        return list;
    }

    public void EnsureTopics(IEnumerable<TopicSpec> topics)
    {
        foreach (var t in topics) Partitions(t.Name, t.Partitions);
    }

    public void Publish(string topic, string? key, byte[] value)
    {
        var parts = Partitions(topic);
        var index = key is null ? 0 : (int)(Crc32(System.Text.Encoding.UTF8.GetBytes(key)) % (uint)parts.Count);
        parts[index].Add((key, value));
    }

    public void Flush() { }

    public ITransportConsumer Consumer(string group, IReadOnlyList<string> topics) => new MemoryConsumer(this, group, topics);

    public IReadOnlyList<Message> Messages(string topic) =>
        Partitions(topic).SelectMany((part, p) => part.Select((m, o) => new Message(topic, p, o, m.Key, m.Value))).ToList();

    private sealed class MemoryConsumer(MemoryTransport transport, string group, IReadOnlyList<string> topics) : ITransportConsumer
    {
        private readonly Dictionary<(string, int), long> position = [];

        public Message? Poll(TimeSpan timeout)
        {
            foreach (var topic in topics)
            {
                var parts = transport.log.GetValueOrDefault(topic) ?? [];
                for (var p = 0; p < parts.Count; p++)
                {
                    var pos = position.TryGetValue((topic, p), out var current) ? current
                        : transport.committed.GetValueOrDefault((group, topic, p));
                    if (pos >= parts[p].Count) continue;
                    position[(topic, p)] = pos + 1;
                    var (key, value) = parts[p][(int)pos];
                    return new Message(topic, p, pos, key, value);
                }
            }
            return null;
        }

        public void Commit(Message message) => transport.committed[(group, message.Topic, message.Partition)] = message.Offset + 1;

        public void Dispose() => position.Clear();
    }
}
