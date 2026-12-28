#!/usr/bin/env python3
"""Check the federation definitions against the repository's Python reference for the declarative model platform.

Reuses tools/yaml-pipeline/yaml_contract.py (platform_errors), the same validator the shared platform fixtures use, so the federation's ownership model is judged by the repo's rules rather than by a second copy of them.
Every model must be `type: atomic|composite` with `ownership.service`, and every service must own exactly the models that
name it (each model has one owner). Negative cases mutate the loaded document and require the exact reason code.

usage: platform_check.py [--definitions DIR]      Exit status 1 on any failure.
"""

import argparse, copy, pathlib, sys

HERE = pathlib.Path(__file__).resolve()
sys.path.insert(0, str(HERE.parents[3] / "tools" / "yaml-pipeline"))
sys.path.insert(0, str(HERE))
import definition_sets  # noqa: E402
from yaml_contract import (
    error_codes,
    is_platform_document,
    load_with_includes,
    platform_errors,
)  # noqa: E402


def load(definitions):
    federation = load_with_includes(definitions / "integration" / "enterprise.yaml")
    services = load_with_includes(definitions / "integration" / "services.yaml")
    models = []
    for domain in federation["domains"]:
        models += load_with_includes(definitions / domain["path"] / "model.yaml")[
            "models"
        ]
    capture = (
        load_with_includes(definitions / federation["capture"])
        if federation.get("capture")
        else None
    )
    sync = (
        load_with_includes(definitions / federation["sync"])
        if federation.get("sync")
        else None
    )
    models += services.get(
        "models", []
    )  # composite projections owned by a platform service (integration/services.yaml)
    # Storage facts: the `kind: db` integrations included by the Runtime root (domains/<n>/integration.yaml, customer-health-db.yaml).
    runtime = load_with_includes(definitions / "federation.yaml")
    integrations = [i for i in runtime.get("integrations", []) if i.get("kind") == "db"]
    return {
        "schemaVersion": 1,
        "domain": {
            "name": federation["federation"]["name"],
            "namespace": "Foundgine.Federation",
            "version": "v1",
        },
        "assets": services["assets"],
        "services": services["services"],
        "models": models,
        "integrations": integrations,
        "capture": capture,
        "sync": sync,
    }


DURATION = __import__("re").compile(r"^[0-9]+(ms|s|m|h)$")


def storage_errors(document):
    """Federation-specific: every model a platform service owns is persisted in that service's database through exactly one
    `kind: db` integration with an explicit key (the sync runtime keys events, inbox rows and projections by it)."""
    errors = []
    per_model = {}
    for i, integration in enumerate(document.get("integrations", [])):
        per_model.setdefault(integration["model"], []).append(i)
        if not integration["db"].get("key"):
            errors.append(
                f"[storage-missing-key] $.integrations[{i}].db.key: integration '{integration['id']}' must declare its key."
            )
    for i, model in enumerate(document["models"]):
        ident = f"{model['name']}@{model['version']}"
        found = per_model.get(ident, [])
        if not found:
            errors.append(
                f"[model-without-db-integration] $.models[{i}]: model '{ident}' has no kind: db integration in its owner's database."
            )
        elif len(found) > 1:
            errors.append(
                f"[model-with-several-db-integrations] $.models[{i}]: model '{ident}' has {len(found)} kind: db integrations."
            )
    return errors


def sync_errors(document):
    """Federation-specific: integration/sync.yaml (transport, relay, consumers, projection aggregates)."""
    sync = document.get("sync")
    if sync is None:
        return []
    errors, body = [], sync["sync"]
    models = {f"{m['name']}@{m['version']}": m for m in document["models"]}
    transport = body.get("transport", {})
    if transport.get("engine") != "kafka":
        errors.append(
            f"[sync-unsupported-transport] $.sync.transport.engine: '{transport.get('engine')}' is not supported (kafka)."
        )
    if not str(transport.get("bootstrapServersRef", "")).startswith("secrets/"):
        errors.append(
            "[sync-bootstrap-not-secret-ref] $.sync.transport.bootstrapServersRef: must be a secrets/<name> reference."
        )
    for key in ("partitions", "replicationFactor"):
        if not isinstance(transport.get(key), int) or transport[key] < 1:
            errors.append(
                f"[sync-invalid-{key.lower()}] $.sync.transport.{key}: must be a positive integer."
            )
    relay = body.get("relay", {})
    if relay.get("mode") not in ("outbox-poller", "debezium"):
        errors.append(
            f"[sync-unsupported-relay] $.sync.relay.mode: '{relay.get('mode')}' is not supported (outbox-poller | debezium)."
        )
    if relay.get("mode") == "outbox-poller" and not DURATION.match(
        str(relay.get("interval", ""))
    ):
        errors.append(
            "[sync-invalid-duration] $.sync.relay.interval: expected a duration such as 500ms."
        )
    services = {s["id"]: s for s in document["services"]}
    composer = {
        s["composition"]["model"]: s for s in document["services"] if "composition" in s
    }
    for i, projection in enumerate(body.get("projections", [])):
        base, ident = f"$.sync.projections[{i}]", projection["model"]
        service = composer.get(ident)
        if service is None:
            errors.append(
                f"[projection-not-composed] {base}.model: '{ident}' is not the composition model of any service."
            )
            continue
        target = models[ident]
        target_props = {p["name"]: p for p in target.get("properties", [])}
        subscribed = {s["model"] for s in service.get("subscriptions", [])}
        parts = {p["model"] for p in service["composition"].get("parts", [])}
        for j, aggregate in enumerate(projection.get("aggregates", [])):
            path, source = f"{base}.aggregates[{j}]", aggregate.get("count")
            prop = target_props.get(aggregate["property"])
            if prop is None:
                errors.append(
                    f"[aggregate-unknown-property] {path}.property: '{aggregate['property']}' is not a property of '{ident}'."
                )
            elif prop["type"] not in ("int32", "int64"):
                errors.append(
                    f"[aggregate-property-not-integer] {path}.property: a count needs an int32/int64 property."
                )
            if source not in subscribed:
                errors.append(
                    f"[aggregate-source-not-subscribed] {path}.count: '{source}' is not among the subscriptions of '{service['id']}'."
                )
                continue
            if source in parts:
                errors.append(
                    f"[aggregate-source-is-part] {path}.count: '{source}' is a one-per-composite part; aggregates are over many rows."
                )
            source_props = {p["name"] for p in models[source].get("properties", [])}
            if aggregate.get("joinProperty") not in source_props:
                errors.append(
                    f"[aggregate-unknown-join] {path}.joinProperty: '{aggregate.get('joinProperty')}' is not a property of '{source}'."
                )
            where = aggregate.get("where")
            if where and where.get("property") not in source_props:
                errors.append(
                    f"[aggregate-unknown-where] {path}.where.property: '{where.get('property')}' is not a property of '{source}'."
                )
    return errors


def capture_errors(document):
    """Federation-specific: Debezium captures the outbox table of every service that publishes events (integration/capture.yaml).

    Not part of the shared platform rules (yaml_contract.platform_errors); the Java loader mirrors these lines in CaptureRules."""
    capture = document.get("capture")
    if capture is None:
        return []
    errors = []
    services = {s["id"]: s for s in document["services"]}
    entries = capture["capture"].get("services", [])
    seen, tables = set(), {}
    for i, entry in enumerate(entries):
        base, sid = f"$.capture.services[{i}]", entry["service"]
        if sid in seen:
            errors.append(
                f"[capture-duplicate-service] {base}.service: service '{sid}' is captured more than once."
            )
        seen.add(sid)
        service = services.get(sid)
        if service is None:
            errors.append(
                f"[capture-unknown-service] {base}.service: unknown service '{sid}'."
            )
        elif "events" not in service:
            errors.append(
                f"[capture-service-without-events] {base}.service: service '{sid}' declares no events, so there is nothing to capture."
            )
        table = entry["outboxTable"]
        if table in tables:
            errors.append(
                f"[capture-duplicate-outbox-table] {base}.outboxTable: outbox table '{table}' is already captured for service '{tables[table]}'."
            )
        tables.setdefault(table, sid)
        if service is not None and table == service.get("persistence", {}).get(
            "inbox", {}
        ).get("table"):
            errors.append(
                f"[capture-outbox-is-inbox] {base}.outboxTable: '{table}' is also the inbox table of service '{sid}'."
            )
    for i, service in enumerate(document["services"]):
        if "events" in service and service["id"] not in seen:
            errors.append(
                f"[capture-missing-service] $.capture.services: service '{service['id']}' publishes events but has no captured outbox table."
            )
    return errors


def check(document):
    """The platform extension only. The older per-model db-integration rule does not apply: federation capabilities live in domain.yaml."""
    models = {f"{m['name']}@{m['version']}": m for m in document["models"]}
    return (
        platform_errors(document, models)
        + capture_errors(document)
        + storage_errors(document)
        + sync_errors(document)
    )


def self_test(document) -> tuple[int, int]:
    """(cases, failures): every rule must reject its broken variant. The mutations assume the Customer360 shape."""
    failures = 0
    cases = 0

    def mutated(label, expected, change):
        nonlocal failures, cases
        cases += 1
        doc = copy.deepcopy(document)
        change(doc)
        got = error_codes(check(doc))
        if expected not in got:
            failures += 1
            print(f"CASE {label}: expected [{expected}] but got {sorted(got)}")

    mutated(
        "model without type", "model-missing-type", lambda d: d["models"][0].pop("type")
    )
    mutated(
        "model without ownership",
        "model-missing-ownership",
        lambda d: d["models"][0].pop("ownership"),
    )
    mutated(
        "owner is not a service",
        "ownership-unknown-service",
        lambda d: d["models"][0]["ownership"].update(service="nobody-api"),
    )
    mutated(
        "owned by one service, owned list by another",
        "owns-conflicts-with-ownership",
        lambda d: d["models"][0]["ownership"].update(service="finance-api"),
    )
    mutated(
        "service owns a model nobody declares",
        "owns-unknown-model",
        lambda d: d["services"][0]["owns"].append("Ghost@v1"),
    )
    mutated(
        "two services share a database",
        "shared-persistence-asset",
        lambda d: d["services"][1]["persistence"].update(
            asset=d["services"][0]["persistence"]["asset"]
        ),
    )
    mutated(
        "duplicate service id",
        "duplicate-service-id",
        lambda d: d["services"][1].update(id=d["services"][0]["id"]),
    )
    mutated(
        "a model with no owning service listing it",
        "owns-missing-model",
        lambda d: d["services"][1]["owns"].pop(0),
    )

    # Events, subscriptions and the inbox-gated composite owned by customer-health-api.
    health = lambda d: next(
        x for x in d["services"] if x["id"] == "customer-health-api"
    )  # noqa: E731
    mutated(
        "wrong events topic",
        "invalid-topic-name",
        lambda d: d["services"][0]["events"].update(topic="foundgine.api.crm.events"),
    )
    mutated(
        "wrong runtime topic",
        "invalid-topic-name",
        lambda d: d["services"][0].update(runtimeTopic="foundgine.api.crm-api.rt"),
    )
    mutated(
        "duplicate subscription",
        "duplicate-subscription",
        lambda d: health(d)["subscriptions"].append(
            dict(health(d)["subscriptions"][0])
        ),
    )
    mutated(
        "subscription from an unknown service",
        "subscription-unknown-service",
        lambda d: health(d)["subscriptions"][0].update({"from": "ghost-api"}),
    )
    mutated(
        "subscription from self",
        "subscription-from-self",
        lambda d: health(d)["subscriptions"][0].update({"from": "customer-health-api"}),
    )
    mutated(
        "subscription source is not the owner",
        "subscription-source-not-owner",
        lambda d: health(d)["subscriptions"][0].update({"from": "finance-api"}),
    )
    mutated(
        "composition of a model the service does not own",
        "composition-model-not-owned",
        lambda d: health(d)["composition"].update(model="Customer@v1"),
    )
    mutated(
        "composition without subscriptions",
        "composition-without-sources",
        lambda d: health(d).pop("subscriptions"),
    )
    mutated(
        "enabled reconciliation without interval",
        "reconciliation-missing-interval",
        lambda d: health(d)["composition"]["reconciliation"].pop("interval"),
    )
    mutated(
        "part that is not subscribed",
        "composition-part-not-subscribed",
        lambda d: health(d)["subscriptions"].pop(2),
    )
    mutated(
        "part join property that does not exist",
        "composition-part-unknown-property",
        lambda d: health(d)["composition"]["parts"][0].update(joinProperty="Nope"),
    )
    mutated(
        "no required part",
        "composition-no-required-part",
        lambda d: [p.update(required=False) for p in health(d)["composition"]["parts"]],
    )
    mutated(
        "composition parts without an inbox",
        "composition-parts-missing-inbox",
        lambda d: health(d)["persistence"].pop("inbox"),
    )
    mutated(
        "cache key with an unknown placeholder",
        "cache-key-unknown-placeholder",
        lambda d: d["services"][0].update(
            cache={
                "provider": "redis",
                "strategy": "refresh-after-commit",
                "key": "foundgine:{id}:{tenant}",
            }
        ),
    )
    mutated(
        "cache key without id",
        "cache-key-missing-id",
        lambda d: d["services"][0].update(
            cache={
                "provider": "redis",
                "strategy": "refresh-after-commit",
                "key": "foundgine:{service}",
            }
        ),
    )
    mutated(
        "composite model nobody composes",
        "composite-model-without-composition",
        lambda d: health(d)["composition"].update(model="Customer@v1"),
    )
    mutated(
        "property references an unknown model",
        "reference-unknown-model",
        lambda d: d["models"][0]["properties"][1].update(references="Ghost@v1"),
    )
    cap = lambda d: d["capture"]["capture"]["services"]  # noqa: E731
    mutated(
        "service captured twice",
        "capture-duplicate-service",
        lambda d: cap(d).append(dict(cap(d)[0], outboxTable="crm_outbox_2")),
    )
    mutated(
        "captured service is unknown",
        "capture-unknown-service",
        lambda d: cap(d)[0].update(service="ghost-api"),
    )
    mutated(
        "captured service publishes nothing",
        "capture-service-without-events",
        lambda d: d["services"][0].pop("events"),
    )
    mutated(
        "two services share an outbox table",
        "capture-duplicate-outbox-table",
        lambda d: cap(d)[1].update(outboxTable="crm_outbox"),
    )
    mutated(
        "outbox table is the inbox table",
        "capture-outbox-is-inbox",
        lambda d: next(
            x for x in cap(d) if x["service"] == "customer-health-api"
        ).update(outboxTable="customer_health_inbox"),
    )
    mutated(
        "service without a captured outbox",
        "capture-missing-service",
        lambda d: cap(d).pop(0),
    )
    integ = lambda d, mid: next(i for i in d["integrations"] if i["model"] == mid)  # noqa: E731
    mutated(
        "db integration in another service's database",
        "integration-asset-differs-from-owner",
        lambda d: integ(d, "Invoice@v1")["db"].update(connectionRef="crm-postgres"),
    )
    mutated(
        "storage fact for an unknown property",
        "storage-unknown-property",
        lambda d: integ(d, "Customer@v1")["db"]["columns"].update(
            Ghost={"name": "ghost"}
        ),
    )
    mutated(
        "two properties mapped to one column",
        "duplicate-column-name",
        lambda d: integ(d, "Customer@v1")["db"]["columns"]["Name"].update(
            name="segment"
        ),
    )
    mutated(
        "owned model without a db integration",
        "model-without-db-integration",
        lambda d: d["integrations"].remove(integ(d, "Ticket@v1")),
    )
    mutated(
        "db integration without a key",
        "storage-missing-key",
        lambda d: integ(d, "Ticket@v1")["db"].pop("key"),
    )
    mutated(
        "model with two db integrations",
        "model-with-several-db-integrations",
        lambda d: d["integrations"].append(copy.deepcopy(integ(d, "Ticket@v1"))),
    )
    syn = lambda d: d["sync"]["sync"]  # noqa: E731
    agg = lambda d: syn(d)["projections"][0]["aggregates"][0]  # noqa: E731
    mutated(
        "unsupported transport",
        "sync-unsupported-transport",
        lambda d: syn(d)["transport"].update(engine="rabbitmq"),
    )
    mutated(
        "literal bootstrap servers",
        "sync-bootstrap-not-secret-ref",
        lambda d: syn(d)["transport"].update(bootstrapServersRef="localhost:9092"),
    )
    mutated(
        "zero partitions",
        "sync-invalid-partitions",
        lambda d: syn(d)["transport"].update(partitions=0),
    )
    mutated(
        "unsupported relay",
        "sync-unsupported-relay",
        lambda d: syn(d)["relay"].update(mode="cron"),
    )
    mutated(
        "bad relay interval",
        "sync-invalid-duration",
        lambda d: syn(d)["relay"].update(interval="soon"),
    )
    mutated(
        "projection of a model nobody composes",
        "projection-not-composed",
        lambda d: syn(d)["projections"][0].update(model="Customer@v1"),
    )
    mutated(
        "aggregate into an unknown property",
        "aggregate-unknown-property",
        lambda d: agg(d).update(property="Nope"),
    )
    mutated(
        "aggregate count into a string",
        "aggregate-property-not-integer",
        lambda d: agg(d).update(property="Name"),
    )
    mutated(
        "aggregate over an unsubscribed model",
        "aggregate-source-not-subscribed",
        lambda d: agg(d).update(count="Invoice@v1"),
    )
    mutated(
        "aggregate over a part",
        "aggregate-source-is-part",
        lambda d: agg(d).update(
            count="Requester@v1", joinProperty="AccountNumber", where=None
        ),
    )
    mutated(
        "aggregate join on an unknown property",
        "aggregate-unknown-join",
        lambda d: agg(d).update(joinProperty="Nope"),
    )
    mutated(
        "aggregate filter on an unknown property",
        "aggregate-unknown-where",
        lambda d: agg(d)["where"].update(property="Nope"),
    )
    mutated(
        "composition cycle",
        "composite-cycle",
        lambda d: d["services"][0].update(
            subscriptions=[
                {"model": "CustomerHealth@v1", "from": "customer-health-api"}
            ],
            composition={"model": "Customer@v1"},
        ),
    )
    return cases, failures


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--definitions", default=str(definition_sets.default_definitions()))
    ap.add_argument(
        "--self-test",
        action="store_true",
        help="also prove the rules reject broken variants of the Customer360 declarations",
    )
    args = ap.parse_args()
    definitions = pathlib.Path(args.definitions)
    name = definitions.resolve().name
    document = load(definitions)
    failures = 0

    # The same domain-owned model files are also compiled as one cross-domain Foundgine.Runtime catalog.
    # This guards the integration root against drift from the platform ownership declarations.
    runtime = load_with_includes(definitions / "federation.yaml")
    runtime_models = {
        f"{m['name']}@{m['version']}": m for m in runtime.get("models", [])
    }
    expected_models = {f"{m['name']}@{m['version']}" for m in document["models"]}
    if set(runtime_models) != expected_models:
        failures += 1
        print(
            f"{name}: Runtime catalog model identities differ from the federation platform declarations."
        )
    runtime_errors = platform_errors(runtime, runtime_models)
    if runtime_errors:
        failures += 1
        print(f"{name}: Runtime catalog platform validation failed:")
        [print("  " + error) for error in runtime_errors]
    workflow_ids = {workflow["id"] for workflow in runtime.get("workflows", [])}
    for integration in (
        i for i in runtime.get("integrations", []) if i.get("kind") == "workflow"
    ):
        workflow_ref = integration.get("workflow", {}).get("workflowRef")
        if workflow_ref not in workflow_ids:
            failures += 1
            print(
                f"Runtime integration '{integration.get('id')}' references unknown workflow '{workflow_ref}'."
            )

    assert is_platform_document(document)
    errors = check(document)
    if errors:
        failures += 1
        print("baseline is not valid under the platform rules:")
        [print("  " + e) for e in errors]

    cases = 0
    if args.self_test and not errors:
        if definitions.resolve().parent.name != "Customer360":
            ap.error(
                "--self-test mutates the Customer360 declarations; point --definitions at that set"
            )
        cases, broken = self_test(document)
        failures += broken

    print(
        f"{name}: {len(document['models'])} models, {len(document['services'])} services, {cases} negative cases, {failures} failure(s)"
    )
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
