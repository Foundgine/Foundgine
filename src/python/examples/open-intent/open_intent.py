"""End-to-end open intent, approved mutation and long-running workflow sample."""

import asyncio
import json
import os
import sys

from foundgine import FoundgineClient


def json_env(name: str, fallback):
    raw = os.environ.get(name)
    return json.loads(raw) if raw else fallback


async def main() -> int:
    base_url = os.environ.get("FOUNDGINE_BASE_URL")
    token = os.environ.get("FOUNDGINE_TOKEN")
    if not base_url or not token:
        print("Set FOUNDGINE_BASE_URL and FOUNDGINE_TOKEN.", file=sys.stderr)
        return 2

    async with FoundgineClient(base_url, token=lambda: os.environ.get("FOUNDGINE_TOKEN")) as client:
        # 1. Open intent: server owns grounding, planning, tenant and authorization checks.
        tools = await client.list_capabilities()
        names = {tool.name for tool in tools}
        print("Discovered capabilities:", ", ".join(sorted(names)))
        if "foundgine_query" not in names:
            raise RuntimeError("Host does not expose foundgine_query")
        result = await client.execute(
            "foundgine_query", {"intentJson": os.environ.get("FOUNDGINE_OPEN_INTENT", "show customer orders")}
        )
        if result.is_error:
            raise RuntimeError(f"Open intent rejected: {result.content}")
        print(
            "Open-intent result:",
            json.dumps(
                result.structured_content if result.structured_content is not None else result.content, indent=2
            ),
        )

        # 2. Mutation lifecycle. The operation shape is deliberately supplied by the host application;
        # this generic SDK sample must not invent domain-specific operation contracts.
        raw_operations = os.environ.get("FOUNDGINE_MUTATION_OPERATIONS")
        if raw_operations:
            operations = json.loads(raw_operations)
            if not isinstance(operations, list) or not operations:
                raise ValueError("FOUNDGINE_MUTATION_OPERATIONS must be a non-empty JSON array")
            dry_run = await client.gateway.dry_run(operations)
            print("Mutation dry-run:", json.dumps(dry_run, indent=2))
            if os.environ.get("FOUNDGINE_REQUEST_APPROVAL") == "true":
                receipt = await client.gateway.request_approval(operations)
                print("Approval requested:", json.dumps(receipt, indent=2))
                approver_token = os.environ.get("FOUNDGINE_APPROVER_TOKEN")
                if not approver_token:
                    print("Execution not attempted: provide a separately authenticated FOUNDGINE_APPROVER_TOKEN.")
                else:
                    async with FoundgineClient(
                        base_url, token=lambda: os.environ.get("FOUNDGINE_APPROVER_TOKEN")
                    ) as approver:
                        executed = await approver.gateway.execute_approved(receipt["handle"])
                        print("Approved mutation result:", json.dumps(executed, indent=2))
        else:
            print("Mutation lifecycle skipped; set FOUNDGINE_MUTATION_OPERATIONS to a host-valid operation array.")

        # 3. Workflow lifecycle. Reuse process + business key to recover/wait on an existing run.
        process = os.environ.get("FOUNDGINE_WORKFLOW_PROCESS")
        business_key = os.environ.get("FOUNDGINE_WORKFLOW_BUSINESS_KEY")
        if process and business_key:
            payload = json_env("FOUNDGINE_WORKFLOW_PAYLOAD", {})
            description = await client.workflows.describe(process)
            print("Workflow steps:", [(step.name, step.requires_approval) for step in description.steps])
            started = await client.workflows.start(process, business_key, payload)
            print("Workflow:", started.workflow_id, "already existed:", started.already_existed)

            decision_step = os.environ.get("FOUNDGINE_WORKFLOW_DECISION_STEP")
            decision = os.environ.get("FOUNDGINE_WORKFLOW_APPROVED")
            approver_token = os.environ.get("FOUNDGINE_WORKFLOW_APPROVER_TOKEN") or os.environ.get(
                "FOUNDGINE_APPROVER_TOKEN"
            )
            if decision_step and decision is not None and approver_token:
                if not any(s.name == decision_step and s.requires_approval for s in description.steps):
                    raise ValueError(f"{decision_step} is not an approval step in this process")
                async with FoundgineClient(base_url, token=lambda: approver_token) as approver:
                    await approver.workflows.decide(
                        process,
                        business_key,
                        decision_step,
                        decision == "true",
                        os.environ.get("FOUNDGINE_WORKFLOW_DECISION_REASON"),
                    )

            if os.environ.get("FOUNDGINE_WORKFLOW_CANCEL") == "true":
                await client.workflows.cancel(process, business_key)
                print("Server-side workflow cancellation requested.")

            timeout = float(os.environ.get("FOUNDGINE_WORKFLOW_TIMEOUT_SECONDS", "300"))
            watch = client.workflows.watch(
                process,
                business_key,
                interval=float(os.environ.get("FOUNDGINE_WORKFLOW_POLL_SECONDS", "1.5")),
                timeout=timeout,
                on_update=lambda status: print("Workflow status:", status.temporal_status),
            )
            try:
                final_status = await watch.done
                print("Workflow finished:", final_status.temporal_status, json.dumps(final_status.raw, indent=2))
            except Exception:
                watch.stop()
                print("Workflow wait ended; resume later with the same process and business key.", file=sys.stderr)
                raise
        else:
            print("Workflow lifecycle skipped; set FOUNDGINE_WORKFLOW_PROCESS and FOUNDGINE_WORKFLOW_BUSINESS_KEY.")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
