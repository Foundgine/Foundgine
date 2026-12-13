using System.Text;
using Confluent.Kafka;
using Confluent.Kafka.Admin;
using Foundgine.Federation.Sync;

namespace Foundgine.Federation.Stitching;

/// <summary>Kafka adapter of the sync transport port: idempotent producer, manually committed consumer.</summary>
public sealed class KafkaTransport(string bootstrapServers, int replicationFactor = 1) : ITransport, IDisposable
{
    private IProducer<string, byte[]>? producer;
    private string? failure;

    private IProducer<string, byte[]> Producer => producer ??= new ProducerBuilder<string, byte[]>(
        new ProducerConfig { BootstrapServers = bootstrapServers, EnableIdempotence = true, Acks = Acks.All }).Build();

    public void EnsureTopics(IEnumerable<TopicSpec> topics)
    {
        using var admin = new AdminClientBuilder(new AdminClientConfig { BootstrapServers = bootstrapServers }).Build();
        try
        {
            admin.CreateTopicsAsync(topics.Select(t => new TopicSpecification
            {
                Name = t.Name, NumPartitions = t.Partitions, ReplicationFactor = (short)replicationFactor,
            })).GetAwaiter().GetResult();
        }
        catch (CreateTopicsException error) when (error.Results.All(r => r.Error.Code is ErrorCode.NoError or ErrorCode.TopicAlreadyExists))
        {
        }
    }

    public void Publish(string topic, string? key, byte[] value) =>
        Producer.Produce(topic, new Message<string, byte[]> { Key = key!, Value = value },
            report => { if (report.Error.IsError) failure = report.Error.Reason; });

    public void Flush()
    {
        var pending = Producer.Flush(TimeSpan.FromSeconds(30));
        var error = Interlocked.Exchange(ref failure, null);
        if (pending > 0 || error is not null) throw new DeliveryException(error ?? $"{pending} messages were not delivered");
    }

    public ITransportConsumer Consumer(string group, IReadOnlyList<string> topics)
    {
        var consumer = new ConsumerBuilder<string, byte[]>(new ConsumerConfig
        {
            BootstrapServers = bootstrapServers, GroupId = group, EnableAutoCommit = false,
            AutoOffsetReset = AutoOffsetReset.Earliest,
        }).Build();
        consumer.Subscribe(topics);
        return new KafkaConsumer(consumer);
    }

    public void Dispose() => producer?.Dispose();

    private sealed class KafkaConsumer(IConsumer<string, byte[]> consumer) : ITransportConsumer
    {
        public Foundgine.Federation.Sync.Message? Poll(TimeSpan timeout)
        {
            var result = consumer.Consume(timeout);
            return result?.Message is null ? null : new Foundgine.Federation.Sync.Message(
                result.Topic, result.Partition.Value, result.Offset.Value, result.Message.Key, result.Message.Value ?? Encoding.UTF8.GetBytes(""));
        }

        public void Commit(Foundgine.Federation.Sync.Message message) =>
            consumer.Commit([new TopicPartitionOffset(message.Topic, new Partition(message.Partition), new Offset(message.Offset + 1))]);

        public void Dispose()
        {
            consumer.Close();
            consumer.Dispose();
        }
    }
}
