"""Federation sync runtime against real PostgreSQL (one fresh database per service per test).

FOUNDGINE_TEST_POSTGRES: libpq connection string of a role that may CREATE DATABASE (skipped when unset).
FOUNDGINE_SECRET_KAFKA_BOOTSTRAP: additionally runs the Kafka round trip (skipped when unset).
Run: sh src/federation/python/run.sh --test
"""
from __future__ import annotations

import datetime as dt
import json
import os
import unittest
import uuid

import psycopg
from psycopg import conninfo

from foundgine_federation_sync.plan import SyncPlan, envelope
from foundgine_federation_sync.relay import OutboxRelay
from foundgine_federation_sync.runtime import Federation
from foundgine_federation_sync.store import OwnerStore, dump
from foundgine_federation_sync.transport import DeliveryError, KafkaTransport, MemoryTransport

ADMIN = os.environ.get("FOUNDGINE_TEST_POSTGRES")
KAFKA = os.environ.get("FOUNDGINE_SECRET_KAFKA_BOOTSTRAP")
PLAN = SyncPlan.load()
EXPECTED_OPEN_TICKETS = {"CUST-1001": 2, "CUST-1002": 1, "CUST-1003": 1, "CUST-1004": 0, "CUST-1005": 0, "CUST-1006": 1}
CRM_TOPIC = "foundgine.api.crm-api.events"
SUPPORT_TOPIC = "foundgine.api.support-api.events"


@unittest.skipUnless(ADMIN, "set FOUNDGINE_TEST_POSTGRES to a role that can CREATE DATABASE")
class SyncTestCase(unittest.TestCase):
    transport_factory = staticmethod(lambda: MemoryTransport(PLAN.data["transport"]["partitions"]))

    def setUp(self):
        suffix = uuid.uuid4().hex[:8]
        self.databases = {s: f"fg_{s.replace('-', '_')}_{suffix}" for s in PLAN.services}
        with psycopg.connect(ADMIN, autocommit=True) as admin:
            for name in self.databases.values():
                admin.execute(f"CREATE DATABASE {name} ENCODING 'UTF8' TEMPLATE template0")
        connections = {s: psycopg.connect(conninfo.make_conninfo(ADMIN, dbname=db), autocommit=True)
                       for s, db in self.databases.items()}
        self.fed = Federation(PLAN, self.transport_factory(), connections=connections)
        self.fed.migrate()
        self.fed.ensure_topics()

    def tearDown(self):
        self.fed.close()
        with psycopg.connect(ADMIN, autocommit=True) as admin:
            for name in self.databases.values():
                admin.execute(f"DROP DATABASE IF EXISTS {name} WITH (FORCE)")

    # ---------------------------------------------------------------------------------------------------- helpers

    def build(self):
        self.fed.seed()
        self.fed.relay()
        return self.fed.consume()

    def health(self) -> dict[str, dict]:
        return {r["customer_number"]: r for r in self.fed.show()}

    def owner(self, service: str) -> OwnerStore:
        return OwnerStore(PLAN, service, self.fed.conn(service), f"{service}-test")

    def sync(self, *services):
        self.fed.relay(list(services) or None)
        return self.fed.consume()

    def ch(self, table: str) -> list[dict]:
        return dump(self.fed.conn("customer-health-api"), "customer_health", table)

    def inject(self, topic: str, event: dict | bytes, key: str = "k"):
        value = event if isinstance(event, bytes) else json.dumps(event).encode()
        self.fed.transport.publish(topic, key, value)
        return self.fed.consume()


class SyncRuntimeTests(SyncTestCase):
    def test_full_build_matches_seed_data(self):
        stats = self.build()
        self.assertEqual(stats["ignored"], 7)  # Invoice@v1 is published by finance-api but not subscribed
        rows = self.health()
        self.assertEqual({k: r["open_tickets"] for k, r in rows.items()}, EXPECTED_OPEN_TICKETS)
        self.assertEqual(rows["CUST-1001"]["name"], "Aroha Logistics")
        self.assertEqual({r["sync_status"] for r in rows.values()}, {"complete"})
        self.assertEqual(self.ch("customer_health_pending"), [])

    def test_incremental_update_emits_composite_event(self):
        self.build()
        before = self.health()["CUST-1004"]["row_version"]
        self.owner("crm-api").upsert("Customer", {"Id": "4", "CustomerNumber": "CUST-1004", "Name": "Pohutukawa Group",
                                                  "Segment": "enterprise", "ChurnRisk": "low"})
        self.sync("crm-api")
        row = self.health()["CUST-1004"]
        self.assertEqual((row["name"], row["segment"], row["row_version"]), ("Pohutukawa Group", "enterprise", before + 1))
        events = [r["payload"] for r in self.ch("customer_health_outbox") if r["aggregate_id"] == "CUST-1004"]
        self.assertEqual(events[-1]["type"], "CustomerHealth.upserted")
        self.assertEqual(events[-1]["data"]["Name"], "Pohutukawa Group")
        self.assertIsNotNone(events[-1]["causationId"])

    def test_ticket_changes_update_aggregate(self):
        self.build()
        support = self.owner("support-api")
        support.upsert("Ticket", {"Id": "T-1", "RequesterAccount": "CUST-1001", "Severity": "high", "Status": "resolved",
                                  "Subject": "Shipment API timeouts"})
        support.upsert("Ticket", {"Id": "T-9", "RequesterAccount": "CUST-1005", "Severity": "low", "Status": "open",
                                  "Subject": "New"})
        self.sync("support-api")
        rows = self.health()
        self.assertEqual((rows["CUST-1001"]["open_tickets"], rows["CUST-1005"]["open_tickets"]), (1, 1))

    def test_duplicate_and_stale_events(self):
        self.build()
        message = self.fed.transport.messages(CRM_TOPIC)[0]
        self.assertEqual(self.inject(CRM_TOPIC, message.value)["duplicate"], 1)
        event = json.loads(message.value)
        stale = envelope("Customer@v1", "upserted", PLAN.service("crm-api"), "crm-old-pod", event["aggregate"]["id"],
                         0, {**event["data"], "Name": "Stale name"})
        self.assertEqual(self.inject(CRM_TOPIC, stale)["stale"], 1)
        self.assertNotEqual(self.health()[event["data"]["CustomerNumber"]]["name"], "Stale name")

    def test_own_origin_and_forged_origin_are_filtered(self):
        self.build()
        own = envelope("Customer@v1", "upserted", PLAN.service("customer-health-api"), "ch-pod", "1", 99,
                       {"Id": "1", "CustomerNumber": "CUST-1001", "Name": "Echo", "Segment": "x", "ChurnRisk": "low"})
        self.assertEqual(self.inject(CRM_TOPIC, own)["own-origin"], 1)
        forged = envelope("Customer@v1", "upserted", PLAN.service("support-api"), "evil", "1", 99,
                          {"Id": "1", "CustomerNumber": "CUST-1001", "Name": "Forged", "Segment": "x", "ChurnRisk": "low"})
        self.assertEqual(self.inject(CRM_TOPIC, forged)["rejected"], 1)
        wrong_model = envelope("Ticket@v1", "upserted", PLAN.service("crm-api"), "crm-pod", "T-77", 1,
                               {"Id": "T-77", "RequesterAccount": "CUST-1001", "Status": "open"})
        self.assertEqual(self.inject(CRM_TOPIC, wrong_model)["rejected"], 1)
        row = self.health()["CUST-1001"]
        self.assertEqual((row["name"], row["open_tickets"]), ("Aroha Logistics", 2))
        outcomes = sorted(r["outcome"] for r in self.ch("customer_health_inbox") if r["outcome"] != "applied")
        self.assertIn("rejected", outcomes)
        self.assertIn("own-origin", outcomes)

    def test_required_part_gate(self):
        self.owner("crm-api").upsert("Customer", {"Id": "7", "CustomerNumber": "CUST-1007", "Name": "Kea Labs",
                                                  "Segment": "smb", "ChurnRisk": "low"})
        self.sync("crm-api")
        self.assertNotIn("CUST-1007", self.health())
        self.assertEqual([r["join_value"] for r in self.ch("customer_health_pending")], ["CUST-1007"])
        self.owner("finance-api").upsert("BillingAccount", {"Id": "BA-7", "CustomerNumber": "CUST-1007", "Currency": "AUD"})
        self.sync("finance-api")
        row = self.health()["CUST-1007"]
        self.assertEqual((row["currency"], row["sync_status"]), ("AUD", "complete"))
        self.assertEqual(self.ch("customer_health_pending"), [])

    def test_deletion_propagation(self):
        self.build()
        self.owner("crm-api").delete("Customer", "2")
        self.sync("crm-api")
        self.assertNotIn("CUST-1002", self.health())
        events = [r["payload"]["type"] for r in self.ch("customer_health_outbox") if r["aggregate_id"] == "CUST-1002"]
        self.assertEqual(events[-1], "CustomerHealth.deleted")
        # Later events for the remaining parts must not resurrect it as pending.
        self.owner("support-api").upsert("Ticket", {"Id": "T-3", "RequesterAccount": "CUST-1002", "Severity": "critical",
                                                    "Status": "resolved", "Subject": "Portal outage"})
        self.sync("support-api")
        self.assertEqual(self.ch("customer_health_pending"), [])
        self.assertEqual(self.fed.consumer().check_completeness(), [])
        self.assertNotIn("CUST-1002", self.health())

    def test_completeness_timeout_marks_incomplete(self):
        self.owner("crm-api").upsert("Customer", {"Id": "8", "CustomerNumber": "CUST-1008", "Name": "Weta Works",
                                                  "Segment": "smb", "ChurnRisk": "low"})
        self.sync("crm-api")
        consumer = self.fed.consumer()
        self.assertEqual(consumer.check_completeness(), [])  # not yet timed out
        later = dt.datetime.now(dt.timezone.utc) + dt.timedelta(minutes=11)
        self.assertEqual(consumer.check_completeness(later), ["CUST-1008"])
        row = self.health()["CUST-1008"]
        self.assertEqual((row["sync_status"], row["currency"]), ("incomplete", None))
        self.owner("finance-api").upsert("BillingAccount", {"Id": "BA-8", "CustomerNumber": "CUST-1008", "Currency": "NZD"})
        self.sync("finance-api")
        row = self.health()["CUST-1008"]
        self.assertEqual((row["sync_status"], row["currency"]), ("complete", "NZD"))

    def test_consumer_restart_resumes_from_committed_offsets(self):
        self.fed.seed()
        self.fed.relay()
        first = self.fed.consumer()
        consumer = self.fed.transport.consumer(first.group, first.topics)
        self.assertEqual(first.run(consumer, max_messages=11), 11)
        consumer.close()  # simulated crash/restart: uncommitted position is lost, committed offsets survive
        stats = self.fed.consume()
        self.assertEqual(stats["handled"], 30 - 11)
        self.assertNotIn("duplicate", stats)
        self.assertEqual({k: r["open_tickets"] for k, r in self.health().items()}, EXPECTED_OPEN_TICKETS)

    def test_relay_failure_rolls_back(self):
        self.fed.seed(["crm-api"])

        class Failing(MemoryTransport):
            def flush(self):
                raise DeliveryError("broker down")

        relay = OutboxRelay(PLAN, "crm-api", self.fed.conn("crm-api"), Failing())
        with self.assertRaises(DeliveryError):
            relay.publish_pending()
        unpublished = [r for r in dump(self.fed.conn("crm-api"), "crm", "crm_outbox") if r["published_at"] is None]
        self.assertEqual(len(unpublished), 6)
        self.assertEqual(self.fed.relay(["crm-api"]), {"crm-api": 6})

    def test_snapshot_bootstrap(self):
        self.fed.seed()
        for service in self.fed.publishers:  # outbox history gone (retention): only current state remains
            schema = PLAN.service(service)["schema"]
            self.fed.conn(service).execute(f"DELETE FROM {schema}.{PLAN.service(service)['outbox']['table']}")
        counts = {s: self.owner(s).snapshot() for s in ("crm-api", "finance-api", "support-api")}
        self.assertEqual(counts, {"crm-api": 6, "finance-api": 13, "support-api": 11})
        self.sync()
        self.assertEqual({k: r["open_tickets"] for k, r in self.health().items()}, EXPECTED_OPEN_TICKETS)
        self.owner("crm-api").snapshot()  # reconciliation at the same versions changes nothing
        self.assertEqual(self.sync("crm-api").get("unchanged"), 6)

    def test_rebuild_from_sources_and_replay(self):
        self.build()
        conn = self.fed.conn("customer-health-api")
        conn.execute("DELETE FROM customer_health.customer_health")
        consumer = self.fed.consumer()
        self.assertEqual(consumer.rebuild(), 6)
        self.assertEqual({k: r["open_tickets"] for k, r in self.health().items()}, EXPECTED_OPEN_TICKETS)
        consumer.reset()
        replay = self.fed.transport.consumer("customer-health-api-replay", consumer.topics)
        self.assertEqual(consumer.run(replay), 30)
        self.assertEqual({k: r["open_tickets"] for k, r in self.health().items()}, EXPECTED_OPEN_TICKETS)

    def test_dead_letter_topic(self):
        self.build()
        self.assertEqual(self.inject(CRM_TOPIC, b"{not json")["dead-lettered"], 1)
        self.assertEqual(self.inject(CRM_TOPIC, {"id": str(uuid.uuid4())})["dead-lettered"], 1)
        dlq = self.fed.transport.messages(PLAN.dead_letter_topic(CRM_TOPIC))
        self.assertEqual(len(dlq), 2)
        self.assertIn("not JSON", json.loads(dlq[0].value)["deadLetter"]["reason"])

    def test_persistent_failure_dead_letters_after_max_attempts(self):
        self.build()
        consumer = self.fed.consumer()
        calls = []

        def broken(event):
            calls.append(event["id"])
            raise RuntimeError("projection bug")

        consumer._apply_source = broken
        event = envelope("Ticket@v1", "upserted", PLAN.service("support-api"), "support-pod", "T-50", 1,
                         {"Id": "T-50", "RequesterAccount": "CUST-1004", "Severity": "low", "Status": "open", "Subject": "x"})
        self.fed.transport.publish(SUPPORT_TOPIC, "T-50", json.dumps(event).encode())
        consumer.run()
        self.assertEqual(len(calls), PLAN.data["consumers"]["maxAttempts"])
        self.assertEqual(len(self.fed.transport.messages(PLAN.dead_letter_topic(SUPPORT_TOPIC))), 1)
        inbox = {r["event_id"]: r["outcome"] for r in self.ch("customer_health_inbox")}
        self.assertEqual(inbox[uuid.UUID(event["id"])], "dead-lettered")
        self.assertEqual(self.health()["CUST-1004"]["open_tickets"], 0)

    def test_migrations_are_checksummed_and_idempotent(self):
        self.assertEqual(self.fed.migrate(), {s: [] for s in PLAN.services})
        conn = self.fed.conn("crm-api")
        conn.execute("UPDATE public.foundgine_schema_history SET checksum = repeat('0', 64)")
        with self.assertRaisesRegex(RuntimeError, "checksum mismatch"):
            self.fed.migrate(["crm-api"])


@unittest.skipUnless(ADMIN and KAFKA, "set FOUNDGINE_TEST_POSTGRES and FOUNDGINE_SECRET_KAFKA_BOOTSTRAP")
class KafkaRoundTripTests(SyncTestCase):
    transport_factory = staticmethod(lambda: KafkaTransport(KAFKA))

    def test_kafka_round_trip(self):
        self.fed.seed()
        self.fed.relay()
        projection = self.fed.consumer()
        consumer = self.fed.transport.consumer(f"customer-health-test-{uuid.uuid4().hex[:8]}", projection.topics)
        try:
            # other tests may have published to the shared topics: only this test's databases are asserted
            projection.run(consumer, idle_polls=10, poll_timeout=1.0)
        finally:
            consumer.close()
        self.assertEqual({k: r["open_tickets"] for k, r in self.health().items() if k in EXPECTED_OPEN_TICKETS},
                         EXPECTED_OPEN_TICKETS)


if __name__ == "__main__":
    unittest.main()
