# Complete open-intent, mutation and workflow sample

This sample demonstrates the same lifecycle using the Python SDK: natural-language open intent, an approved mutation, and a long-running Temporal workflow. It uses existing SDK surfaces; it does not implement authorization or orchestration in the client.

## Configure

Required:

- `FOUNDGINE_BASE_URL`: Foundgine host URL.
- `FOUNDGINE_TOKEN`: short-lived token for the initiating caller.

Open intent:

- `FOUNDGINE_OPEN_INTENT`: natural-language request (default: `show customer orders`).

Optional mutation demonstration:

- `FOUNDGINE_MUTATION_OPERATIONS`: JSON array of operations matching the host's configured gateway contract. No generic domain operation shape is invented here.
- `FOUNDGINE_REQUEST_APPROVAL=true`: create an approval request after dry-run.
- `FOUNDGINE_APPROVER_TOKEN`: token for a distinct, authorised approver. The SDK will not execute the approval using the requester's identity.

Optional workflow demonstration:

- `FOUNDGINE_WORKFLOW_PROCESS` and `FOUNDGINE_WORKFLOW_BUSINESS_KEY`: registered process and durable business key. Reuse the same pair to reconnect to an existing workflow after client restart.
- `FOUNDGINE_WORKFLOW_PAYLOAD`: optional JSON workflow payload (default `{}`).
- `FOUNDGINE_WORKFLOW_TIMEOUT_SECONDS`: wait timeout (default 300 seconds (5 minutes)).
- `FOUNDGINE_WORKFLOW_POLL_SECONDS`: polling interval (default 1.5 seconds).
- `FOUNDGINE_WORKFLOW_CANCEL=true`: explicitly request server-side cancellation (distinct from timing out the client wait).
- `FOUNDGINE_WORKFLOW_DECISION_STEP`, `FOUNDGINE_WORKFLOW_APPROVED=true|false`, `FOUNDGINE_WORKFLOW_DECISION_REASON`, and `FOUNDGINE_WORKFLOW_APPROVER_TOKEN`: optionally submit a human decision for a declared approval step using a separately authenticated approver.

## Run

```sh
python -m venv .venv
. .venv/bin/activate  # Windows: .venv\Scripts\activate
pip install -e ../../
FOUNDGINE_BASE_URL=https://your-host.example FOUNDGINE_TOKEN="$FOUNDGINE_TOKEN" python open_intent.py
```

## Lifecycle and security notes

1. `foundgine_query` receives natural language. The host performs lexical grounding, semantic resolution, planning and authorization. Tool discovery is advisory, never an authorization grant.
2. Mutation operations are dry-run first. `requestApproval` creates a one-time approval receipt; `executeApproved` is called only by a separate approver identity in this example. The host remains authoritative for approval policy, warrant validation, replay protection and execution authorization. A receipt handle is sensitive and should not be logged in production.
3. Workflow start is idempotently addressed by process + business key. Status polling uses the SDK workflow client. A workflow approval decision is a separate workflow signal/decision, not the mutation approval receipt. The server stamps the decision subject from its trusted security context; there is no caller-identity field in `decide`.
4. Timeout or client cancellation stops waiting; it does not imply that the server-side workflow was cancelled. To cancel the workflow itself, call `client.workflows.cancel(process, businessKey)` using an authorised caller. Reconnect with the same process and business key rather than starting a replacement workflow.
5. Use separate least-privilege tokens for requester and approver. Never place tokens in prompts, operation payloads or source control.

The host must expose `foundgine_query`, the gateway mutation routes, and the workflow process routes for the corresponding optional sections. Operation JSON and workflow process names are host/domain configuration, not SDK constants.
