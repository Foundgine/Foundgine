"""Event transport port with a Kafka adapter (confluent-kafka) and an in-memory adapter for tests and demos.

Both adapters honour the same contract: one topic per publishing service, message key = "<tenant>:<aggregate id>" (so one
aggregate's events stay ordered on one partition), consumer groups with committed offsets, at-least-once delivery.
"""

from __future__ import annotations

import zlib
from dataclasses import dataclass


@dataclass(frozen=True)
class Message:
    topic: str
    partition: int
    offset: int
    key: str | None
    value: bytes


class MemoryTransport:
    """Partitioned in-process log. Committed offsets survive a consumer restart (a new consumer of the same group resumes)."""

    def __init__(self, partitions: int = 3):
        self.partitions = partitions
        self.log: dict[str, list[list[tuple[str | None, bytes]]]] = {}
        self.committed: dict[tuple[str, str, int], int] = {}

    def ensure_topics(self, topics):
        for topic in topics:
            self.log.setdefault(
                topic["name"],
                [[] for _ in range(topic.get("partitions", self.partitions))],
            )

    def publish(self, topic: str, key: str | None, value: bytes) -> None:
        partitions = self.log.setdefault(topic, [[] for _ in range(self.partitions)])
        index = zlib.crc32(key.encode()) % len(partitions) if key is not None else 0
        partitions[index].append((key, value))

    def flush(self) -> None:
        pass

    def consumer(self, group: str, topics: list[str]) -> "MemoryConsumer":
        return MemoryConsumer(self, group, topics)

    def messages(self, topic: str) -> list[Message]:
        return [
            Message(topic, p, o, k, v)
            for p, part in enumerate(self.log.get(topic, []))
            for o, (k, v) in enumerate(part)
        ]


class MemoryConsumer:
    def __init__(self, transport: MemoryTransport, group: str, topics: list[str]):
        self.transport, self.group, self.topics = transport, group, topics
        self.position = {}

    def poll(self, timeout: float = 0.0) -> Message | None:
        for topic in self.topics:
            for p, part in enumerate(self.transport.log.get(topic, [])):
                pos = self.position.get(
                    (topic, p), self.transport.committed.get((self.group, topic, p), 0)
                )
                if pos < len(part):
                    self.position[(topic, p)] = pos + 1
                    key, value = part[pos]
                    return Message(topic, p, pos, key, value)
        return None

    def commit(self, message: Message) -> None:
        self.transport.committed[(self.group, message.topic, message.partition)] = (
            message.offset + 1
        )

    def close(self) -> None:
        self.position.clear()


class DeliveryError(Exception):
    pass


class KafkaTransport:
    """confluent-kafka adapter: idempotent producer (acks=all), manual commits after the database transaction."""

    def __init__(
        self,
        bootstrap_servers: str,
        client_id: str = "foundgine-federation-sync",
        extra: dict | None = None,
    ):
        from confluent_kafka import (
            Producer,
        )  # imported lazily: the in-memory path needs no Kafka client

        self.bootstrap = bootstrap_servers
        self.extra = dict(extra or {})
        self.client_id = client_id
        self.producer = Producer(
            {
                "bootstrap.servers": bootstrap_servers,
                "client.id": client_id,
                "enable.idempotence": True,
                "acks": "all",
                **self.extra,
            }
        )
        self.failures: list[str] = []

    def ensure_topics(self, topics) -> None:
        from confluent_kafka.admin import AdminClient, NewTopic

        admin = AdminClient({"bootstrap.servers": self.bootstrap, **self.extra})
        existing = set(admin.list_topics(timeout=10).topics)
        wanted = [
            NewTopic(
                t["name"],
                num_partitions=t["partitions"],
                replication_factor=t["replicationFactor"],
                config=t.get("config", {}),
            )
            for t in topics
            if t["name"] not in existing
        ]
        for name, future in admin.create_topics(wanted).items() if wanted else []:
            future.result()

    def _delivered(self, error, message):
        if error is not None:
            self.failures.append(f"{message.topic()}: {error}")

    def publish(self, topic: str, key: str | None, value: bytes) -> None:
        self.producer.produce(
            topic,
            key=key.encode() if key is not None else None,
            value=value,
            on_delivery=self._delivered,
        )
        self.producer.poll(0)

    def flush(self) -> None:
        remaining = self.producer.flush(30)
        if remaining or self.failures:
            failures, self.failures = self.failures, []
            raise DeliveryError(f"{remaining} undelivered message(s); {failures}")

    def consumer(self, group: str, topics: list[str]) -> "KafkaConsumer":
        return KafkaConsumer(self, group, topics)


class KafkaConsumer:
    def __init__(self, transport: KafkaTransport, group: str, topics: list[str]):
        from confluent_kafka import Consumer

        self.consumer = Consumer(
            {
                "bootstrap.servers": transport.bootstrap,
                "group.id": group,
                "enable.auto.commit": False,
                "auto.offset.reset": "earliest",
                **transport.extra,
            }
        )
        self.consumer.subscribe(topics)

    def poll(self, timeout: float = 1.0) -> Message | None:
        message = self.consumer.poll(timeout)
        if message is None:
            return None
        if message.error():
            from confluent_kafka import KafkaError

            if message.error().code() == KafkaError._PARTITION_EOF:
                return None
            raise DeliveryError(str(message.error()))
        key = message.key().decode() if message.key() is not None else None
        return Message(
            message.topic(), message.partition(), message.offset(), key, message.value()
        )

    def commit(self, message: Message) -> None:
        from confluent_kafka import TopicPartition

        self.consumer.commit(
            offsets=[
                TopicPartition(message.topic, message.partition, message.offset + 1)
            ],
            asynchronous=False,
        )

    def close(self) -> None:
        self.consumer.close()
