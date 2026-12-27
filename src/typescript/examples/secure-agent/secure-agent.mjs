import { FoundgineClient } from "@foundgine/typescript";

const { FOUNDGINE_BASE_URL: baseUrl, FOUNDGINE_TOKEN: token } = process.env;
if (!baseUrl || !token) {
  console.error("Set FOUNDGINE_BASE_URL and FOUNDGINE_TOKEN.");
  process.exit(2);
}

const client = new FoundgineClient({
  baseUrl,
  // Resolve on every request so a token refresh can be supplied by the host application.
  token: async () => process.env.FOUNDGINE_TOKEN,
});

try {
  const tools = await client.listCapabilities();
  const names = new Set(tools.map((tool) => tool.name));
  console.log("Available tools:", [...names].sort().join(", "));

  const toolName = "foundgine_query_semantic";
  if (!names.has(toolName)) {
    console.error(`The host does not expose ${toolName}; no request was made.`);
    process.exitCode = 3;
  } else {
    const intent = {
      rootEntity: process.env.FOUNDGINE_ROOT_ENTITY ?? "Customer",
      selections: [{ field: process.env.FOUNDGINE_SELECT_FIELD ?? "Name" }],
      limit: 10,
    };
    const result = await client.execute(toolName, { intentJson: JSON.stringify(intent) });
    if (result.isError) {
      console.error("The host rejected the tool call:", result.content);
      process.exitCode = 4;
    } else {
      console.log(JSON.stringify(result.structuredContent ?? result.content, null, 2));
    }
  }
} finally {
  await client.close();
}
