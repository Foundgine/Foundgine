# Scale out with KEDA. Your business logic does not change.

Foundgine is built so you can run many identical copies (replicas) of your application. Add copies when traffic rises and remove them when it falls. Every copy applies the same meaning, validation and permissions, so scaling is a deployment decision, not a rewrite.

(This text was previously shown as a section on the home page.)

## Every replica behaves the same

Your business description is frozen when the application starts and is never changed afterwards, so each copy reads the same definition. The permission checks keep no per-user memory inside the process.

## Shared checks stay shared

One-time-use approvals (warrants), instant revocation and MCP sessions can be kept in a shared store (Redis, Valkey or Garnet, anchored in PostgreSQL), so a request is checked the same way whichever copy receives it. If that shared state cannot be confirmed, the check fails closed.

## Background work is safe to multiply

Outbox workers claim work with row locking (`FOR UPDATE SKIP LOCKED`) and use idempotency keys, so adding workers does not double-process an event. Workflows run on Temporal, which you scale separately.

## KEDA decides how many copies

KEDA is a Kubernetes event-driven autoscaler. Point it at the signal that matters to you, such as request rate, CPU, or outbox backlog, and it adds or removes replicas of your Foundgine-based service.

### Example: scale an API on request rate and an outbox worker on backlog (for developers)

```yaml
apiVersion: keda.sh/v1alpha1
kind: ScaledObject
metadata:
  name: orders-api
spec:
  scaleTargetRef:
    name: orders-api            # your Deployment that hosts Foundgine
  minReplicaCount: 2            # keep at least two for availability
  maxReplicaCount: 20
  cooldownPeriod: 300
  triggers:
    - type: prometheus
      metadata:
        serverAddress: http://prometheus.monitoring:9090
        query: sum(rate(http_server_requests_total{app="orders-api"}[1m]))
        threshold: "100"        # target requests per second, per replica
---
apiVersion: keda.sh/v1alpha1
kind: ScaledObject
metadata:
  name: outbox-worker
spec:
  scaleTargetRef:
    name: outbox-worker
  minReplicaCount: 1
  maxReplicaCount: 10
  triggers:
    - type: postgresql
      metadata:
        connectionFromEnv: PG_CONN
        query: "SELECT count(*) FROM foundgine_outbox WHERE published_at IS NULL"
        targetQueryValue: "500"
```

The manifests above are a starting point, not a benchmarked result. Metric names, thresholds and the outbox column are examples: adjust them to your cluster and schema. Foundgine does not publish a throughput figure for autoscaled deployments; measure your own workload, as the [scalability run](https://foundgine.io/agent-benchmark/run-2/) shows that speed depends on the workload. Shared state (Redis, PostgreSQL, Temporal) must be sized for the replica count you allow.

[Deployment topologies](https://foundgine.io/foundgine-overview#deployments-wire) · [Shared replay and revocation across replicas](https://foundgine.io/foundgine-overview#redis-lua-internals) · [Capacity sizing](https://foundgine.io/foundgine-overview#capacity-sizing-slos)
