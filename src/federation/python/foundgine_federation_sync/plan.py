"""The generated sync plan, value conversion and the event envelope."""
from __future__ import annotations

import datetime as dt
import json
import os
import socket
import uuid
from decimal import Decimal
from pathlib import Path

REPO = Path(__file__).resolve().parents[4]
DEFAULT_PLAN = REPO / "src" / "enterprise" / "federation" / "generated" / "sync-plan.v1.json"
DEFAULT_DEFINITIONS = REPO / "src" / "enterprise" / "federation" / "definitions"


class PlanError(Exception):
    pass


class SyncPlan:
    def __init__(self, data: dict, path: Path | None = None):
        if data.get("schemaVersion") != 1:
            raise PlanError(f"unsupported sync plan schemaVersion {data.get('schemaVersion')!r}")
        self.data, self.path = data, path
        self.services = {s["id"]: s for s in data["services"]}
        self.tables = {t["model"]: (s, t) for s in data["services"] for t in s["tables"]}

    @classmethod
    def load(cls, path: Path | str = DEFAULT_PLAN) -> "SyncPlan":
        path = Path(path)
        return cls(json.loads(path.read_text(encoding="utf-8")), path)

    @property
    def fingerprint(self) -> str:
        return self.data["fingerprint"]

    def service(self, service_id: str) -> dict:
        try:
            return self.services[service_id]
        except KeyError:
            raise PlanError(f"unknown service '{service_id}'") from None

    def table(self, model: str) -> dict:
        try:
            return self.tables[model][1]
        except KeyError:
            raise PlanError(f"unknown model '{model}'") from None

    def owner_of(self, model: str) -> dict:
        return self.tables[model][0]

    def model_id(self, service: dict, name: str) -> str:
        """Accepts 'Customer' or 'Customer@v1' for a model the service owns."""
        for table in service["tables"]:
            if name in (table["model"], table["name"]):
                return table["model"]
        raise PlanError(f"service '{service['id']}' does not own model '{name}'")

    def connection_info(self, service: dict) -> str:
        env = service["database"]["environment"]
        value = os.environ.get(env)
        if not value:
            raise PlanError(f"set {env} to the connection string of {service['database']['secretRef']} "
                            f"(service {service['id']})")
        return value

    def bootstrap_servers(self) -> str:
        env = self.data["transport"]["environment"]
        value = os.environ.get(env)
        if not value:
            raise PlanError(f"set {env} to the Kafka bootstrap servers ({self.data['transport']['bootstrapServersRef']})")
        return value

    def dead_letter_topic(self, topic: str) -> str:
        return topic + self.data["consumers"]["deadLetterSuffix"]


def instance_id(service_id: str) -> str:
    return os.environ.get("FOUNDGINE_INSTANCE_ID") or f"{service_id}-{socket.gethostname()}-{os.getpid()}"


# ------------------------------------------------------------------------------------------------------ values

def to_db(column: dict, value):
    """A YAML/JSON value -> the Python value psycopg binds for the column's model type."""
    if value is None:
        return None
    kind = column["type"]
    if kind == "decimal":
        return Decimal(str(value))
    if kind == "date":
        return value if isinstance(value, dt.date) else dt.date.fromisoformat(str(value))
    if kind == "datetime":
        return value if isinstance(value, dt.datetime) else dt.datetime.fromisoformat(str(value))
    if kind in ("int32", "int64"):
        return int(value)
    if kind in ("bool", "boolean"):
        return value if isinstance(value, bool) else str(value).lower() == "true"
    return str(value)


def to_json(column: dict, value):
    """A database value -> its canonical JSON form in event payloads (decimals and dates as strings: no float drift)."""
    if value is None:
        return None
    if isinstance(value, Decimal):
        return format(value, "f")
    if isinstance(value, (dt.date, dt.datetime)):
        return value.isoformat()
    if isinstance(value, uuid.UUID):
        return str(value)
    return value


def aggregate_id(table: dict, data: dict) -> str:
    return "|".join(str(data[k]) for k in table["key"])


def envelope(model: str, event: str, service: dict, instance: str, aggregate: str, version: int, data: dict,
             correlation_id: str | None = None, causation_id: str | None = None) -> dict:
    name, _, model_version = model.partition("@")
    event_id = str(uuid.uuid4())
    return {
        "id": event_id,
        "type": f"{name}.{event}",
        "schemaVersion": 1,
        "model": {"name": name, "version": model_version},
        "origin": {"serviceId": service["id"], "instanceId": instance},
        "aggregate": {"id": aggregate, "version": version},
        "correlationId": correlation_id or event_id,
        "causationId": causation_id,
        "timestamp": dt.datetime.now(dt.timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z"),
        "data": data,
    }


def event_kind(env: dict) -> str:
    return env["type"].rpartition(".")[2]
