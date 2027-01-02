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
from foundgine_federation_sync.transport import (
    DeliveryError,
    KafkaTransport,
    MemoryTransport,
)

ADMIN = os.environ.get("FOUNDGINE_TEST_POSTGRES")
KAFKA = os.environ.get("FOUNDGINE_SECRET_KAFKA_BOOTSTRAP")
PLAN = SyncPlan.load()
TENANT, OTHER = (
    "dev-tenant",
    "other-tenant",
)  # the tenants of domains/<d>/data.yaml and data.other-tenant.yaml
EXPECTED_OPEN_TICKETS = {
    "CUST-1001": 2,
    "CUST-1002": 1,
    "CUST-1003": 1,
    "CUST-1004": None,
    "CUST-1005": 0,
    "CUST-1006": 1,
}
EXPECTED_OTHER_OPEN_TICKETS = {"CUST-2001": 1, "CUST-2002": None}
EVENTS = 43  # subscribed topics, both tenants: crm 6+2, finance 17+5, support 11+2 (commerce is not subscribed)
CRM_TOPIC = "foundgine.api.crm-api.events"
SUPPORT_TOPIC = "foundgine.api.support-api.events"


class BoundOwner:
    """An OwnerStore with the tenant fixed, so tests read like one tenant's service while every write still names it."""

    def __init__(self, store: OwnerStore, tenant: str):
        self.store, self.tenant = store, tenant

    def upsert(self, model, data, correlation_id=None):
        return self.store.upsert(model, data, correlation_id, tenant=self.tenant)

    def delete(self, model, key, correlation_id=None):
        return self.store.delete(model, key, correlation_id, tenant=self.tenant)

    def snapshot(self, model=None):
        return self.store.snapshot(model)  # every tenant's rows


@unittest.skipUnless(
    ADMIN, "set FOUNDGINE_TEST_POSTGRES to a role that can CREATE DATABASE"
)
class SyncTestCase(unittest.TestCase):
    transport_factory = staticmethod(
        lambda: MemoryTransport(PLAN.data["transport"]["partitions"])
    )

    def setUp(self):
        suffix = uuid.uuid4().hex[:8]
        self.databases = {
            s: f"fg_{s.replace('-', '_')}_{suffix}" for s in PLAN.services
        }
        with psycopg.connect(ADMIN, autocommit=True) as admin:
            for name in self.databases.values():
                admin.execute(
                    f"CREATE DATABASE {name} ENCODING 'UTF8' TEMPLATE template0"
                )
        connections = {
            s: psycopg.connect(
                conninfo.make_conninfo(ADMIN, dbname=db), autocommit=True
            )
            for s, db in self.databases.items()
        }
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

    def health(self, tenant: str = TENANT) -> dict[str, dict]:
        return {
            r["customer_number"]: r for r in self.fed.show() if r["tenant_id"] == tenant
        }

    def owner(self, service: str, tenant: str = TENANT) -> BoundOwner:
        return BoundOwner(
            OwnerStore(PLAN, service, self.fed.conn(service), f"{service}-test"), tenant
        )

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
        self.assertEqual(
            stats["ignored"], 14
        )  # Invoice@v1 and Payment@v1 (both tenants) are published but not subscribed
        rows = self.health()
        self.assertEqual(
            {k: r["open_tickets"] for k, r in rows.items()}, EXPECTED_OPEN_TICKETS
        )
        self.assertEqual(rows["CUST-1001"]["name"], "Aroha Logistics")
        self.assertEqual({r["sync_status"] for r in rows.values()}, {"complete"})
        self.assertEqual(self.ch("customer_health_pending"), [])
        other = self.health(OTHER)
        self.assertEqual(
            {k: r["open_tickets"] for k, r in other.items()},
            EXPECTED_OTHER_OPEN_TICKETS,
        )
        self.assertEqual(other["CUST-2001"]["name"], "Waitomo Dairy")
        self.assertEqual({r["tenant_id"] for r in self.fed.show()}, {TENANT, OTHER})

    def test_incremental_update_emits_composite_event(self):
        self.build()
        before = self.health()["CUST-1004"]["row_version"]
        self.owner("crm-api").upsert(
            "Customer",
            {
                "Id": "4",
                "CustomerNumber": "CUST-1004",
                "Name": "Pohutukawa Group",
                "Segment": "enterprise",
                "ChurnRisk": "low",
            },
        )
        self.sync("crm-api")
        row = self.health()["CUST-1004"]
        self.assertEqual(
            (row["name"], row["segment"], row["row_version"]),
            ("Pohutukawa Group", "enterprise", before + 1),
        )
        events = [
            r["payload"]
            for r in self.ch("customer_health_outbox")
            if r["aggregate_id"] == "CUST-1004"
        ]
        self.assertEqual(events[-1]["type"], "CustomerHealth.upserted")
        self.assertEqual(events[-1]["data"]["Name"], "Pohutukawa Group")
        self.assertIsNotNone(events[-1]["causationId"])

    def test_open_tickets_are_unknown_until_support_knows_the_customer(self):
        self.build()
        self.assertIsNone(self.health()["CUST-1004"]["open_tickets"])
        self.owner("support-api").upsert(
            "Requester",
            {"AccountNumber": "CUST-1004", "DisplayName": "Pohutukawa Retail"},
        )
        self.sync("support-api")
        self.assertEqual(self.health()["CUST-1004"]["open_tickets"], 0)

    def lose_support_events(self):
        """The events leave the outbox without ever reaching the topic."""
        self.fed.conn("support-api").execute(
            f"DELETE FROM {PLAN.service('support-api')['schema']}.{PLAN.service('support-api')['outbox']['table']}"
        )

    def open_ticket(self, ticket="T-60", status="open"):
        support = self.owner("support-api")
        support.upsert(
            "Requester",
            {"AccountNumber": "CUST-1004", "DisplayName": "Pohutukawa Retail"},
        )
        support.upsert(
            "Ticket",
            {
                "Id": ticket,
                "RequesterAccount": "CUST-1004",
                "Severity": "low",
                "Status": status,
                "Subject": "x",
            },
        )

    def test_repair_recovers_a_dropped_event(self):
        self.build()
        self.open_ticket()
        self.lose_support_events()
        self.sync("support-api")
        self.assertIsNone(self.health()["CUST-1004"]["open_tickets"])
        result = self.fed.repair()
        self.assertEqual((result["failed"], result["republished"]), ([], 2))
        self.sync("support-api")
        self.assertEqual(self.health()["CUST-1004"]["open_tickets"], 1)

    def test_repair_backs_off_for_a_customer_the_owner_does_not_know(self):
        self.build()
        consumer = self.fed.consumer()
        now = self.fed.conn("customer-health-api").execute("SELECT now()").fetchone()[0]

        def asked(at):
            return [r for r in consumer.claim_repairs(at) if r["key"] == "CUST-1004"]

        self.assertEqual(
            [r["model"] for r in asked(now)], ["Requester@v1", "Ticket@v1"]
        )
        self.assertEqual(asked(now + dt.timedelta(seconds=30)), [])
        self.assertEqual(len(asked(now + dt.timedelta(minutes=1))), 2)
        self.assertEqual(
            asked(now + dt.timedelta(minutes=2)), []
        )  # waits twice as long
        self.assertEqual(len(asked(now + dt.timedelta(minutes=3))), 2)

    def test_query_does_not_answer_from_a_stale_copy(self):
        self.build()
        self.open_ticket()
        self.sync("support-api")
        self.assertEqual(
            self.fed.query("dev-tenant", "CUST-1004")["reconciliation"]["status"],
            "current",
        )
        self.open_ticket(
            status="closed"
        )  # a newer version, and its event never arrives
        self.lose_support_events()
        self.assertEqual(self.health()["CUST-1004"]["open_tickets"], 1)

        answer = self.fed.query("dev-tenant", "CUST-1004")
        self.assertEqual(answer["open_tickets"], 0)
        self.assertEqual(answer["reconciliation"]["status"], "refreshed")
        self.sync("support-api")  # the query asked Support to publish again
        self.assertEqual(self.health()["CUST-1004"]["open_tickets"], 0)
        later = dt.datetime.now(dt.timezone.utc) + dt.timedelta(minutes=5)
        self.assertEqual(
            self.fed.query("dev-tenant", "CUST-1004", now=later)["reconciliation"][
                "status"
            ],
            "current",
        )
        self.assertNotIn(
            "CUST-1004", {r["join_value"] for r in self.ch("customer_health_repairs")}
        )

    def test_query_returns_null_for_a_domain_it_cannot_reach(self):
        self.build()
        self.open_ticket()
        self.sync("support-api")

        def support_down(request):
            if request["service"] == "support-api":
                raise ConnectionError("support is down")
            return self.fed.ask_owner(request)

        answer = self.fed.query("dev-tenant", "CUST-1004", ask=support_down)
        self.assertIsNone(answer["open_tickets"])
        self.assertEqual(answer["reconciliation"]["status"], "unverified")

    def test_query_sees_a_deleted_row_and_stays_in_its_tenant(self):
        self.build()
        self.open_ticket()
        self.sync("support-api")
        self.owner("support-api").delete("Ticket", "T-60")
        self.lose_support_events()
        answer = self.fed.query("dev-tenant", "CUST-1004")
        self.assertEqual(
            (answer["open_tickets"], answer["reconciliation"]["status"]),
            (0, "refreshed"),
        )
        self.assertIsNone(self.fed.query("no-such-tenant", "CUST-1004"))
        with self.assertRaises(ValueError):
            self.owner("support-api").store.snapshot(
                "Requester", where=("AccountNumber", "CUST-1004")
            )

    def test_a_recreated_row_continues_above_its_delete(self):
        self.build()
        self.open_ticket()
        self.sync("support-api")
        self.owner("support-api").delete("Ticket", "T-60")
        self.sync("support-api")
        self.open_ticket()
        self.assertNotIn("stale", self.sync("support-api"))
        self.assertEqual(self.health()["CUST-1004"]["open_tickets"], 1)
        for workflow in ("customer-health", "customer-collections"):
            self.assertEqual(
                self.fed.read("dev-tenant", "CUST-1004", workflow)["open_tickets"], 1
            )

    def test_a_recreated_row_whose_delete_was_lost_is_seen_and_repaired(self):
        self.build()
        self.open_ticket()
        self.sync("support-api")
        self.owner("support-api").delete("Ticket", "T-60")
        self.open_ticket(status="closed")
        self.lose_support_events()
        answer = self.fed.read("dev-tenant", "CUST-1004", "customer-collections")
        self.assertEqual(
            (answer["open_tickets"], answer["reconciliation"]["status"]),
            (0, "refreshed"),
        )
        self.sync("support-api")  # the republish the read asked for
        self.assertEqual(self.health()["CUST-1004"]["open_tickets"], 0)

    def test_reset_and_snapshot_repair_a_projection_stuck_by_a_restarted_version(self):
        self.build()
        self.open_ticket()
        self.sync("support-api")
        self.owner("support-api").delete("Ticket", "T-60")
        self.sync("support-api")
        # Without its tombstone the owner restarts at version 1, as it did before the fix.
        self.fed.conn("support-api").execute("DELETE FROM support.aggregate_versions")
        self.open_ticket()
        self.sync("support-api")
        self.assertEqual(self.health()["CUST-1004"]["open_tickets"], 0)
        self.fed.consumer().reset()
        for service in self.fed.publishers:
            self.owner(service).store.snapshot()
        self.sync()
        self.assertEqual(self.health()["CUST-1004"]["open_tickets"], 1)

    def test_read_follows_the_workflow_consistency(self):
        self.build()
        self.open_ticket()
        self.sync("support-api")
        asked = []

        def ask(request):
            asked.append(request["service"])
            return self.fed.ask_owner(request)

        self.open_ticket(status="closed")
        self.lose_support_events()
        record = self.fed.read("dev-tenant", "CUST-1004", "customer-health", ask=ask)
        self.assertEqual(
            set(asked), {"finance-api"}
        )  # only finance is verified for this workflow
        self.assertEqual(
            (record["open_tickets"], record["reconciliation"]["status"]), (1, "cached")
        )

        for record in (
            self.fed.read(
                "dev-tenant", "CUST-1004", "customer-health", require_verified=True
            ),
            self.fed.read("dev-tenant", "CUST-1004", "customer-collections"),
        ):
            self.assertEqual(record["open_tickets"], 0)
        with self.assertRaises(ValueError):
            self.fed.read("dev-tenant", "CUST-1004", "no-such-workflow")

    def test_ticket_changes_update_aggregate(self):
        self.build()
        support = self.owner("support-api")
        support.upsert(
            "Ticket",
            {
                "Id": "T-1",
                "RequesterAccount": "CUST-1001",
                "Severity": "high",
                "Status": "resolved",
                "Subject": "Shipment API timeouts",
            },
        )
        support.upsert(
            "Ticket",
            {
                "Id": "T-9",
                "RequesterAccount": "CUST-1005",
                "Severity": "low",
                "Status": "open",
                "Subject": "New",
            },
        )
        self.sync("support-api")
        rows = self.health()
        self.assertEqual(
            (rows["CUST-1001"]["open_tickets"], rows["CUST-1005"]["open_tickets"]),
            (1, 1),
        )

    def test_duplicate_and_stale_events(self):
        self.build()
        message = self.fed.transport.messages(CRM_TOPIC)[0]
        self.assertEqual(self.inject(CRM_TOPIC, message.value)["duplicate"], 1)
        event = json.loads(message.value)
        stale = envelope(
            "Customer@v1",
            "upserted",
            PLAN.service("crm-api"),
            "crm-old-pod",
            event["aggregate"]["id"],
            0,
            {**event["data"], "Name": "Stale name"},
            tenant=event["tenant"],
        )
        self.assertEqual(self.inject(CRM_TOPIC, stale)["stale"], 1)
        self.assertNotEqual(
            self.health()[event["data"]["CustomerNumber"]]["name"], "Stale name"
        )

    def test_own_origin_and_forged_origin_are_filtered(self):
        self.build()
        own = envelope(
            "Customer@v1",
            "upserted",
            PLAN.service("customer-health-api"),
            "ch-pod",
            "1",
            99,
            {
                "Id": "1",
                "CustomerNumber": "CUST-1001",
                "Name": "Echo",
                "Segment": "x",
                "ChurnRisk": "low",
            },
            tenant=TENANT,
        )
        self.assertEqual(self.inject(CRM_TOPIC, own)["own-origin"], 1)
        forged = envelope(
            "Customer@v1",
            "upserted",
            PLAN.service("support-api"),
            "evil",
            "1",
            99,
            {
                "Id": "1",
                "CustomerNumber": "CUST-1001",
                "Name": "Forged",
                "Segment": "x",
                "ChurnRisk": "low",
            },
            tenant=TENANT,
        )
        self.assertEqual(self.inject(CRM_TOPIC, forged)["rejected"], 1)
        wrong_model = envelope(
            "Ticket@v1",
            "upserted",
            PLAN.service("crm-api"),
            "crm-pod",
            "T-77",
            1,
            {"Id": "T-77", "RequesterAccount": "CUST-1001", "Status": "open"},
            tenant=TENANT,
        )
        self.assertEqual(self.inject(CRM_TOPIC, wrong_model)["rejected"], 1)
        row = self.health()["CUST-1001"]
        self.assertEqual((row["name"], row["open_tickets"]), ("Aroha Logistics", 2))
        outcomes = sorted(
            r["outcome"]
            for r in self.ch("customer_health_inbox")
            if r["outcome"] != "applied"
        )
        self.assertIn("rejected", outcomes)
        self.assertIn("own-origin", outcomes)

    def test_required_part_gate(self):
        self.owner("crm-api").upsert(
            "Customer",
            {
                "Id": "7",
                "CustomerNumber": "CUST-1007",
                "Name": "Kea Labs",
                "Segment": "smb",
                "ChurnRisk": "low",
            },
        )
        self.sync("crm-api")
        self.assertNotIn("CUST-1007", self.health())
        self.assertEqual(
            [r["join_value"] for r in self.ch("customer_health_pending")], ["CUST-1007"]
        )
        self.owner("finance-api").upsert(
            "BillingAccount",
            {"Id": "BA-7", "CustomerNumber": "CUST-1007", "Currency": "AUD"},
        )
        self.sync("finance-api")
        row = self.health()["CUST-1007"]
        self.assertEqual((row["currency"], row["sync_status"]), ("AUD", "complete"))
        self.assertEqual(self.ch("customer_health_pending"), [])

    def test_deletion_propagation(self):
        self.build()
        self.owner("crm-api").delete("Customer", "2")
        self.sync("crm-api")
        self.assertNotIn("CUST-1002", self.health())
        events = [
            r["payload"]["type"]
            for r in self.ch("customer_health_outbox")
            if r["aggregate_id"] == "CUST-1002"
        ]
        self.assertEqual(events[-1], "CustomerHealth.deleted")
        # Later events for the remaining parts must not resurrect it as pending.
        self.owner("support-api").upsert(
            "Ticket",
            {
                "Id": "T-3",
                "RequesterAccount": "CUST-1002",
                "Severity": "critical",
                "Status": "resolved",
                "Subject": "Portal outage",
            },
        )
        self.sync("support-api")
        self.assertEqual(self.ch("customer_health_pending"), [])
        self.assertEqual(self.fed.consumer().check_completeness(), [])
        self.assertNotIn("CUST-1002", self.health())

    def test_completeness_timeout_marks_incomplete(self):
        self.owner("crm-api").upsert(
            "Customer",
            {
                "Id": "8",
                "CustomerNumber": "CUST-1008",
                "Name": "Weta Works",
                "Segment": "smb",
                "ChurnRisk": "low",
            },
        )
        self.sync("crm-api")
        consumer = self.fed.consumer()
        self.assertEqual(consumer.check_completeness(), [])  # not yet timed out
        later = dt.datetime.now(dt.timezone.utc) + dt.timedelta(minutes=11)
        self.assertEqual(consumer.check_completeness(later), ["CUST-1008"])
        row = self.health()["CUST-1008"]
        self.assertEqual((row["sync_status"], row["currency"]), ("incomplete", None))
        self.owner("finance-api").upsert(
            "BillingAccount",
            {"Id": "BA-8", "CustomerNumber": "CUST-1008", "Currency": "NZD"},
        )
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
        self.assertEqual(stats["handled"], EVENTS - 11)
        self.assertNotIn("duplicate", stats)
        self.assertEqual(
            {k: r["open_tickets"] for k, r in self.health().items()},
            EXPECTED_OPEN_TICKETS,
        )

    def test_relay_failure_rolls_back(self):
        self.fed.seed(["crm-api"])

        class Failing(MemoryTransport):
            def flush(self):
                raise DeliveryError("broker down")

        relay = OutboxRelay(PLAN, "crm-api", self.fed.conn("crm-api"), Failing())
        with self.assertRaises(DeliveryError):
            relay.publish_pending()
        unpublished = [
            r
            for r in dump(self.fed.conn("crm-api"), "crm", "crm_outbox")
            if r["published_at"] is None
        ]
        self.assertEqual(len(unpublished), 8)
        self.assertEqual(self.fed.relay(["crm-api"]), {"crm-api": 8})

    def test_snapshot_bootstrap(self):
        self.fed.seed()
        for service in (
            self.fed.publishers
        ):  # outbox history gone (retention): only current state remains
            schema = PLAN.service(service)["schema"]
            self.fed.conn(service).execute(
                f"DELETE FROM {schema}.{PLAN.service(service)['outbox']['table']}"
            )
        counts = {
            s: self.owner(s).snapshot()
            for s in ("crm-api", "finance-api", "support-api")
        }
        self.assertEqual(counts, {"crm-api": 8, "finance-api": 22, "support-api": 13})
        self.sync()
        self.assertEqual(
            {k: r["open_tickets"] for k, r in self.health().items()},
            EXPECTED_OPEN_TICKETS,
        )
        self.assertEqual(
            {k: r["open_tickets"] for k, r in self.health(OTHER).items()},
            EXPECTED_OTHER_OPEN_TICKETS,
        )
        self.owner(
            "crm-api"
        ).snapshot()  # reconciliation at the same versions changes nothing
        self.assertEqual(self.sync("crm-api").get("unchanged"), 8)

    def test_rebuild_from_sources_and_replay(self):
        self.build()
        conn = self.fed.conn("customer-health-api")
        conn.execute("DELETE FROM customer_health.customer_health")
        consumer = self.fed.consumer()
        self.assertEqual(consumer.rebuild(), 8)
        self.assertEqual(
            {k: r["open_tickets"] for k, r in self.health().items()},
            EXPECTED_OPEN_TICKETS,
        )
        consumer.reset()
        replay = self.fed.transport.consumer(
            "customer-health-api-replay", consumer.topics
        )
        self.assertEqual(consumer.run(replay), EVENTS)
        self.assertEqual(
            {k: r["open_tickets"] for k, r in self.health(OTHER).items()},
            EXPECTED_OTHER_OPEN_TICKETS,
        )
        self.assertEqual(
            {k: r["open_tickets"] for k, r in self.health().items()},
            EXPECTED_OPEN_TICKETS,
        )

    def test_dead_letter_topic(self):
        self.build()
        self.assertEqual(self.inject(CRM_TOPIC, b"{not json")["dead-lettered"], 1)
        self.assertEqual(
            self.inject(CRM_TOPIC, {"id": str(uuid.uuid4())})["dead-lettered"], 1
        )
        event = json.loads(self.fed.transport.messages(CRM_TOPIC)[0].value)
        invalid = [
            {**event, "id": str(uuid.uuid4()), "tenant": t}
            for t in ("", " padded ", 7, "x" * 129)
        ]
        invalid.append(
            {k: v for k, v in event.items() if k != "tenant"}
            | {"id": str(uuid.uuid4())}
        )  # no tenant at all
        invalid.append(
            {**event, "id": str(uuid.uuid4()), "schemaVersion": 1}
        )  # pre-tenancy envelope
        for bad in invalid:
            self.assertEqual(
                self.inject(CRM_TOPIC, bad)["dead-lettered"], 1, bad.get("tenant")
            )
        dlq = self.fed.transport.messages(PLAN.dead_letter_topic(CRM_TOPIC))
        self.assertEqual(len(dlq), 2 + len(invalid))
        self.assertEqual(self.health()["CUST-1001"]["name"], "Aroha Logistics")
        self.assertIn("not JSON", json.loads(dlq[0].value)["deadLetter"]["reason"])

    def test_persistent_failure_dead_letters_after_max_attempts(self):
        self.build()
        consumer = self.fed.consumer()
        calls = []

        def broken(event):
            calls.append(event["id"])
            raise RuntimeError("projection bug")

        consumer._apply_source = broken
        event = envelope(
            "Ticket@v1",
            "upserted",
            PLAN.service("support-api"),
            "support-pod",
            "T-50",
            1,
            {
                "Id": "T-50",
                "RequesterAccount": "CUST-1004",
                "Severity": "low",
                "Status": "open",
                "Subject": "x",
            },
            tenant=TENANT,
        )
        self.fed.transport.publish(SUPPORT_TOPIC, "T-50", json.dumps(event).encode())
        consumer.run()
        self.assertEqual(len(calls), PLAN.data["consumers"]["maxAttempts"])
        self.assertEqual(
            len(self.fed.transport.messages(PLAN.dead_letter_topic(SUPPORT_TOPIC))), 1
        )
        inbox = {r["event_id"]: r["outcome"] for r in self.ch("customer_health_inbox")}
        self.assertEqual(inbox[uuid.UUID(event["id"])], "dead-lettered")
        self.assertIsNone(self.health()["CUST-1004"]["open_tickets"])

    def test_migrations_are_checksummed_and_idempotent(self):
        self.assertEqual(self.fed.migrate(), {s: [] for s in PLAN.services})
        conn = self.fed.conn("crm-api")
        conn.execute(
            "UPDATE public.foundgine_schema_history SET checksum = repeat('0', 64)"
        )
        with self.assertRaisesRegex(RuntimeError, "checksum mismatch"):
            self.fed.migrate(["crm-api"])


class TenantIsolationTests(SyncTestCase):
    """The same business keys in two tenants never meet: not in storage, joins, counts, deletes, pending waits or events."""

    def test_same_ids_coexist_in_both_tenants(self):
        self.build()
        self.assertEqual(
            self.fed.conn("crm-api")
            .execute("SELECT count(*) FROM crm.customers")
            .fetchone()[0],
            8,
        )
        tickets = self.fed.conn("support-api").execute(
            "SELECT tenant_id FROM support.tickets WHERE id = 'T-1' ORDER BY 1"
        )
        self.assertEqual(sorted(r[0] for r in tickets.fetchall()), [TENANT, OTHER])
        crm = self.fed.conn("crm-api")
        names = crm.execute(
            "SELECT tenant_id, name FROM crm.customers WHERE id = '1'"
        ).fetchall()
        self.assertEqual(
            sorted(names), [(TENANT, "Aroha Logistics"), (OTHER, "Waitomo Dairy")]
        )  # one id, two customers

    def test_events_carry_their_tenant(self):
        self.build()
        for service in self.fed.publishers:
            outbox = PLAN.service(service)["outbox"]["table"]
            schema = PLAN.service(service)["schema"]
            for row in dump(self.fed.conn(service), schema, outbox):
                self.assertEqual(row["tenant_id"], row["payload"]["tenant"])
                self.assertEqual(row["payload"]["schemaVersion"], 2)
        composites = {r["payload"]["tenant"] for r in self.ch("customer_health_outbox")}
        self.assertEqual(composites, {TENANT, OTHER})

    def test_kafka_key_is_tenant_and_aggregate(self):
        self.build()
        for topic in (CRM_TOPIC, SUPPORT_TOPIC):
            messages = self.fed.transport.messages(topic)
            self.assertTrue(messages)
            for m in messages:
                event = json.loads(m.value)
                self.assertEqual(m.key, f"{event['tenant']}:{event['aggregate']['id']}")
        keys = {m.key for m in self.fed.transport.messages(CRM_TOPIC)}
        self.assertIn("dev-tenant:1", keys)
        self.assertIn(
            "other-tenant:1", keys
        )  # same aggregate id, two tenants, two keys

    def test_ticket_counts_do_not_cross_tenants(self):
        self.build()
        # T-1 exists in both tenants (resolving the dev-tenant one must not touch other-tenant's open T-1)
        self.owner("support-api").upsert(
            "Ticket",
            {
                "Id": "T-1",
                "RequesterAccount": "CUST-1001",
                "Severity": "high",
                "Status": "resolved",
                "Subject": "Shipment API timeouts",
            },
        )
        self.sync("support-api")
        self.assertEqual(self.health()["CUST-1001"]["open_tickets"], 1)
        self.assertEqual(self.health(OTHER)["CUST-2001"]["open_tickets"], 1)

    def test_same_join_value_in_two_tenants_is_two_composites(self):
        self.build()
        for tenant, name in ((TENANT, "Tenant A name"), (OTHER, "Tenant B name")):
            self.owner("crm-api", tenant).upsert(
                "Customer",
                {
                    "Id": "90",
                    "CustomerNumber": "CUST-9000",
                    "Name": name,
                    "Segment": "smb",
                    "ChurnRisk": "low",
                },
            )
            self.owner("finance-api", tenant).upsert(
                "BillingAccount",
                {
                    "Id": "BA-90",
                    "CustomerNumber": "CUST-9000",
                    "Currency": "NZD" if tenant == TENANT else "AUD",
                },
            )
        self.sync()
        a, b = self.health()["CUST-9000"], self.health(OTHER)["CUST-9000"]
        self.assertEqual((a["name"], a["currency"]), ("Tenant A name", "NZD"))
        self.assertEqual((b["name"], b["currency"]), ("Tenant B name", "AUD"))

    def test_required_part_of_one_tenant_does_not_complete_the_other(self):
        self.owner("crm-api", TENANT).upsert(
            "Customer",
            {
                "Id": "91",
                "CustomerNumber": "CUST-9100",
                "Name": "A",
                "Segment": "smb",
                "ChurnRisk": "low",
            },
        )
        self.owner("finance-api", OTHER).upsert(
            "BillingAccount",
            {"Id": "BA-91", "CustomerNumber": "CUST-9100", "Currency": "NZD"},
        )
        self.sync()
        self.assertNotIn("CUST-9100", self.health())
        self.assertNotIn("CUST-9100", self.health(OTHER))
        pending = {
            (r["tenant_id"], r["join_value"])
            for r in self.ch("customer_health_pending")
        }
        self.assertEqual(pending, {(TENANT, "CUST-9100"), (OTHER, "CUST-9100")})
        later = dt.datetime.now(dt.timezone.utc) + dt.timedelta(
            minutes=11
        )  # timeout acts per tenant
        self.assertEqual(
            self.fed.consumer().check_completeness(later), ["CUST-9100", "CUST-9100"]
        )
        self.assertEqual(self.health()["CUST-9100"]["currency"], None)
        self.assertEqual(self.health(OTHER)["CUST-9100"]["name"], None)

    def test_delete_in_one_tenant_leaves_the_other(self):
        self.build()
        self.owner("crm-api", OTHER).upsert(
            "Customer",
            {
                "Id": "2",
                "CustomerNumber": "CUST-1002",
                "Name": "Clash",
                "Segment": "smb",
                "ChurnRisk": "low",
            },
        )
        self.owner("finance-api", OTHER).upsert(
            "BillingAccount",
            {"Id": "BA-5", "CustomerNumber": "CUST-1002", "Currency": "NZD"},
        )
        self.sync()
        self.assertIn("CUST-1002", self.health(OTHER))
        self.owner("crm-api", TENANT).delete("Customer", "2")
        self.sync("crm-api")
        self.assertNotIn("CUST-1002", self.health())
        self.assertEqual(self.health(OTHER)["CUST-1002"]["name"], "Clash")

    def test_same_event_version_is_independent_per_tenant(self):
        self.build()
        events = [json.loads(m.value) for m in self.fed.transport.messages(CRM_TOPIC)]
        event = next(
            e for e in events if e["tenant"] == TENANT and e["aggregate"]["id"] == "3"
        )  # only dev-tenant has customer 3
        self.assertNotIn("CUST-1003", self.health(OTHER))
        twin = {**event, "id": str(uuid.uuid4()), "tenant": OTHER}
        # same model, aggregate id and version, other tenant: its own source state, so neither stale nor unchanged
        self.assertEqual(self.inject(CRM_TOPIC, twin).get("stale"), None)
        count = self.fed.conn("customer-health-api").execute(
            "SELECT count(*) FROM customer_health.customer_health_sources WHERE model = 'Customer@v1' AND aggregate_id = '3'"
        )
        self.assertEqual(count.fetchone()[0], 2)

    def test_owner_writes_require_a_valid_tenant(self):
        crm = OwnerStore(PLAN, "crm-api", self.fed.conn("crm-api"), "crm-test")
        row = {
            "Id": "5",
            "CustomerNumber": "CUST-5",
            "Name": "n",
            "Segment": "smb",
            "ChurnRisk": "low",
        }
        with self.assertRaises(TypeError):
            crm.upsert("Customer", row)
        for bad in ("", " x", None, "x" * 129):
            with self.assertRaises(ValueError):
                crm.upsert("Customer", row, tenant=bad)
        with self.assertRaises(
            psycopg.errors.CheckViolation
        ):  # the column constraint is the second line of defence
            self.fed.conn("crm-api").execute(
                "INSERT INTO crm.customers (tenant_id, id, customer_number, name, segment, churn_risk)"
                " VALUES ('', 'z', 'z', 'z', 'z', 'low')"
            )

    def test_foreign_keys_are_tenant_scoped(self):
        self.build()
        finance = self.fed.conn("finance-api")
        with self.assertRaises(
            psycopg.errors.ForeignKeyViolation
        ):  # BA-1 exists, but only in other-tenant
            finance.execute(
                "INSERT INTO finance.invoices (tenant_id, id, billing_account_id, amount, due_date, status)"
                " VALUES ('dev-tenant', 'INV-X', 'BA-9999', 1, '2026-01-01', 'open')"
            )

    def test_seed_can_be_limited_to_a_tenant(self):
        self.assertEqual(
            self.fed.conn("crm-api")
            .execute("SELECT count(*) FROM crm.customers")
            .fetchone()[0],
            0,
        )
        from foundgine_federation_sync.store import seed

        seed(
            PLAN,
            "crm-api",
            self.fed.conn("crm-api"),
            "crm-test",
            self.fed.definitions,
            tenants=[OTHER],
        )
        tenants = {
            r[0]
            for r in self.fed.conn("crm-api")
            .execute("SELECT tenant_id FROM crm.customers")
            .fetchall()
        }
        self.assertEqual(tenants, {OTHER})


@unittest.skipUnless(
    ADMIN and KAFKA, "set FOUNDGINE_TEST_POSTGRES and FOUNDGINE_SECRET_KAFKA_BOOTSTRAP"
)
class KafkaRoundTripTests(SyncTestCase):
    transport_factory = staticmethod(lambda: KafkaTransport(KAFKA))

    def test_kafka_round_trip(self):
        self.fed.seed()
        self.fed.relay()
        projection = self.fed.consumer()
        consumer = self.fed.transport.consumer(
            f"customer-health-test-{uuid.uuid4().hex[:8]}", projection.topics
        )
        try:
            # other tests may have published to the shared topics: only this test's databases are asserted
            projection.run(consumer, idle_polls=10, poll_timeout=1.0)
        finally:
            consumer.close()
        self.assertEqual(
            {
                k: r["open_tickets"]
                for k, r in self.health().items()
                if k in EXPECTED_OPEN_TICKETS
            },
            EXPECTED_OPEN_TICKETS,
        )
        self.assertEqual(
            {k: r["open_tickets"] for k, r in self.health(OTHER).items()},
            EXPECTED_OTHER_OPEN_TICKETS,
        )


if __name__ == "__main__":
    unittest.main()
