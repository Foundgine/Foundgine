"""The SupplyChain definition set through the sync runtime, against real PostgreSQL (see test_sync.py for the environment).

Customer360 is covered in depth by test_sync.py; this proves a second set builds, aggregates and gates the same way from its own
plan: supplier-health composite = Supplier + CarrierAccount (required) + ComplianceProfile (optional) + an incident count.
"""

from __future__ import annotations

import os
import unittest
import uuid

import psycopg
from psycopg import conninfo

from foundgine_federation_sync.plan import REPO, SyncPlan
from foundgine_federation_sync.runtime import Federation
from foundgine_federation_sync.store import OwnerStore
from foundgine_federation_sync.transport import MemoryTransport

ADMIN = os.environ.get("FOUNDGINE_TEST_POSTGRES")
PLAN_FILE = REPO / "codegen" / "output" / "SupplyChain" / "sync" / "sync-plan.v1.json"
if not PLAN_FILE.is_file():
    raise unittest.SkipTest(
        "the SupplyChain definition set is not in this repository (no generated sync plan)"
    )
PLAN = SyncPlan.load(PLAN_FILE)
DEFINITIONS = REPO / "codegen" / "input" / "SupplyChain" / "definitions"
TENANT, OTHER = "dev-tenant", "other-tenant"
EXPECTED_OPEN_INCIDENTS = {
    "S-1001": 2,
    "S-1002": 1,
    "S-1003": 1,
    "S-1004": 0,
    "S-1005": 0,
    "S-1006": 1,
}
EXPECTED_OTHER_OPEN_INCIDENTS = {"S-2001": 1, "S-2002": 0}


@unittest.skipUnless(
    ADMIN, "set FOUNDGINE_TEST_POSTGRES to a role that can CREATE DATABASE"
)
class SupplyChainSyncTests(unittest.TestCase):
    def setUp(self):
        suffix = uuid.uuid4().hex[:8]
        self.databases = {
            s: f"fgsc_{s.replace('-', '_')}_{suffix}" for s in PLAN.services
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
        self.fed = Federation(
            PLAN,
            MemoryTransport(PLAN.data["transport"]["partitions"]),
            definitions=DEFINITIONS,
            connections=connections,
        )
        self.fed.migrate()
        self.fed.ensure_topics()

    def tearDown(self):
        self.fed.close()
        with psycopg.connect(ADMIN, autocommit=True) as admin:
            for name in self.databases.values():
                admin.execute(f"DROP DATABASE IF EXISTS {name} WITH (FORCE)")

    def build(self):
        self.fed.seed()
        self.fed.relay()
        return self.fed.consume()

    def health(self, tenant: str = TENANT) -> dict[str, dict]:
        return {
            r["supplier_code"]: r for r in self.fed.show() if r["tenant_id"] == tenant
        }

    def owner(self, service: str) -> OwnerStore:
        return OwnerStore(PLAN, service, self.fed.conn(service), f"{service}-test")

    def sync(self):
        self.fed.relay()
        return self.fed.consume()

    def test_the_plan_is_the_supplychain_plan(self):
        self.assertEqual(
            {
                "procurement-api",
                "logistics-api",
                "compliance-api",
                "supplier-health-api",
            },
            set(PLAN.services),
        )

    def test_full_build_matches_seed_data(self):
        stats = self.build()
        self.assertEqual(
            14, stats["ignored"]
        )  # PurchaseOrder (4+1) and Shipment (7+2) are published but not subscribed
        rows = self.health()
        self.assertEqual(
            EXPECTED_OPEN_INCIDENTS, {k: r["open_incidents"] for k, r in rows.items()}
        )
        self.assertEqual("Pacific Steel", rows["S-1001"]["name"])
        self.assertEqual(
            ("FOB", "ISO 9001"),
            (rows["S-1001"]["incoterm"], rows["S-1001"]["certification"]),
        )
        self.assertIsNone(
            rows["S-1004"]["certification"]
        )  # no compliance profile: the optional part is simply absent
        self.assertEqual({"complete"}, {r["sync_status"] for r in rows.values()})
        other = self.health(OTHER)
        self.assertEqual(
            EXPECTED_OTHER_OPEN_INCIDENTS,
            {k: r["open_incidents"] for k, r in other.items()},
        )
        self.assertEqual({TENANT, OTHER}, {r["tenant_id"] for r in self.fed.show()})

    def test_incident_changes_update_the_count(self):
        self.build()
        compliance = self.owner("compliance-api")
        compliance.upsert(
            "ComplianceIncident",
            {
                "Id": "I-1",
                "VendorCode": "S-1001",
                "Severity": "high",
                "Status": "resolved",
                "Summary": "Weld certification lapsed",
            },
            tenant=TENANT,
        )
        compliance.upsert(
            "ComplianceIncident",
            {
                "Id": "I-9",
                "VendorCode": "S-1005",
                "Severity": "low",
                "Status": "open",
                "Summary": "Missing manifest",
            },
            tenant=TENANT,
        )
        self.sync()
        rows = self.health()
        self.assertEqual(
            (1, 1), (rows["S-1001"]["open_incidents"], rows["S-1005"]["open_incidents"])
        )
        self.assertEqual(
            EXPECTED_OTHER_OPEN_INCIDENTS,
            {k: r["open_incidents"] for k, r in self.health(OTHER).items()},
        )

    def test_a_supplier_without_a_carrier_account_waits_for_it(self):
        self.build()
        self.owner("procurement-api").upsert(
            "Supplier",
            {
                "Id": "7",
                "SupplierCode": "S-1007",
                "Name": "Kea Metals",
                "Country": "NZ",
                "Tier": "tier-2",
                "RiskRating": "low",
            },
            tenant=TENANT,
        )
        self.sync()
        self.assertNotIn("S-1007", self.health())  # CarrierAccount is a required part
        self.owner("logistics-api").upsert(
            "CarrierAccount",
            {"Id": "CA-7", "SupplierCode": "S-1007", "Incoterm": "CIF"},
            tenant=TENANT,
        )
        self.sync()
        row = self.health()["S-1007"]
        self.assertEqual(
            ("Kea Metals", "CIF", 0),
            (row["name"], row["incoterm"], row["open_incidents"]),
        )


if __name__ == "__main__":
    unittest.main()
