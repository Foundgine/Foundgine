"""Reference sync runtime for the Customer360 federation.

Consumes the generated sync plan (src/enterprise/federation/generated/sync-plan.v1.json) and runs the declared data flow:
owner write + transactional outbox -> relay -> Kafka topic per service -> consumer + inbox -> composite projection.
It is the executable reference for the C# and Java hosts, like the Python stitching executor in src/platform.
"""
__all__ = ["plan", "transport", "store", "relay", "projection", "runtime"]
