import { FoundgineClient, init } from "@foundgine/wasm";

const env = process.env;
const { FOUNDGINE_BASE_URL: baseUrl, FOUNDGINE_TOKEN: token } = env;
if (!baseUrl || !token) {
  console.error("Set FOUNDGINE_BASE_URL and FOUNDGINE_TOKEN.");
  process.exit(2);
}
const parseJson = (name, fallback) => env[name] ? JSON.parse(env[name]) : fallback;
await init();
const createClient = (credential) => new FoundgineClient({ baseUrl, token: async () => credential });
const requester = createClient(token);

try {
  // 1. Open intent through MCP. Discovery does not grant permission to execute a capability.
  const tools = await requester.listCapabilities();
  const names = new Set(tools.map((tool) => tool.name));
  console.log("Discovered capabilities:", [...names].sort().join(", "));
  if (!names.has("foundgine_query")) throw new Error("Host does not expose foundgine_query");
  const query = await requester.execute("foundgine_query", {
    intentJson: env.FOUNDGINE_OPEN_INTENT ?? "show customer orders",
  });
  if (query.isError) throw new Error(`Open intent rejected: ${JSON.stringify(query.content)}`);
  console.log("Open-intent result:", JSON.stringify(query.structuredContent ?? query.content, null, 2));

  // 2. Mutation lifecycle uses a real operation supplied by the host application.
  if (env.FOUNDGINE_MUTATION_OPERATIONS) {
    const operations = parseJson("FOUNDGINE_MUTATION_OPERATIONS", []);
    if (!Array.isArray(operations) || operations.length === 0) throw new Error("FOUNDGINE_MUTATION_OPERATIONS must be a non-empty JSON array");
    const dryRun = await requester.gateway.dryRun(operations);
    console.log("Mutation dry-run:", JSON.stringify(dryRun, null, 2));
    if (env.FOUNDGINE_REQUEST_APPROVAL === "true") {
      const receipt = await requester.gateway.requestApproval(operations);
      console.log("Approval requested:", JSON.stringify(receipt, null, 2));
      if (!env.FOUNDGINE_APPROVER_TOKEN) {
        console.log("Execution not attempted: provide a separately authenticated FOUNDGINE_APPROVER_TOKEN.");
      } else {
        const approver = createClient(env.FOUNDGINE_APPROVER_TOKEN);
        try {
          const executed = await approver.gateway.executeApproved(receipt.handle);
          console.log("Approved mutation result:", JSON.stringify(executed, null, 2));
        } finally { await approver.close(); }
      }
    }
  } else {
    console.log("Mutation lifecycle skipped; set FOUNDGINE_MUTATION_OPERATIONS to a host-valid operation array.");
  }

  // 3. Start or reconnect to a workflow by its durable business key, then poll until terminal.
  const process = env.FOUNDGINE_WORKFLOW_PROCESS;
  const businessKey = env.FOUNDGINE_WORKFLOW_BUSINESS_KEY;
  if (process && businessKey) {
    const description = await requester.workflows.describe(process);
    console.log("Workflow steps:", description.steps.map((s) => ({ name: s.name, requiresApproval: s.requiresApproval })));
    const started = await requester.workflows.start(process, businessKey, parseJson("FOUNDGINE_WORKFLOW_PAYLOAD", {}));
    console.log("Workflow:", started.workflowId, "already existed:", started.alreadyExisted);

    const decisionStep = env.FOUNDGINE_WORKFLOW_DECISION_STEP;
    if (decisionStep && env.FOUNDGINE_WORKFLOW_APPROVED !== undefined && env.FOUNDGINE_WORKFLOW_APPROVER_TOKEN) {
      if (!description.steps.some((s) => s.name === decisionStep && s.requiresApproval)) throw new Error(`${decisionStep} is not an approval step in this process`);
      const approver = createClient(env.FOUNDGINE_WORKFLOW_APPROVER_TOKEN);
      try {
        await approver.workflows.decide(process, businessKey, decisionStep, env.FOUNDGINE_WORKFLOW_APPROVED === "true", env.FOUNDGINE_WORKFLOW_DECISION_REASON);
      } finally { await approver.close(); }
    }

    if (env.FOUNDGINE_WORKFLOW_CANCEL === "true") {
      await requester.workflows.cancel(process, businessKey);
      console.log("Server-side workflow cancellation requested.");
    }
    const timeoutMs = Number(env.FOUNDGINE_WORKFLOW_TIMEOUT_MS ?? 300000);
    const watch = requester.workflows.watch(process, businessKey, {
      intervalMs: Number(env.FOUNDGINE_WORKFLOW_POLL_MS ?? 1500), timeoutMs,
      onUpdate: (status) => console.log("Workflow status:", status.temporalStatus),
    });
    try {
      const finalStatus = await watch.done;
      console.log("Workflow finished:", finalStatus.temporalStatus, JSON.stringify(finalStatus.raw, null, 2));
    } catch (error) {
      console.error("Workflow wait ended; resume later with the same process and business key. A client timeout does not cancel the server workflow.");
      throw error;
    }
  } else {
    console.log("Workflow lifecycle skipped; set FOUNDGINE_WORKFLOW_PROCESS and FOUNDGINE_WORKFLOW_BUSINESS_KEY.");
  }
} finally {
  await requester.close();
}
