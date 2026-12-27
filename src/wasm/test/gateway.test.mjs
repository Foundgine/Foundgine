import { test } from "node:test";
import assert from "node:assert/strict";
import { FoundgineClient, FoundgineHttpError, init } from "../js/index.js";


await init();

test("gateway approval routes, token and refusal; GraphQL errors are data", async () => {
  const calls = [];
  const fetch = async (url, init) => {
    calls.push([init.method, String(url), init.headers.Authorization, init.redirect]);
    if (String(url).endsWith("/graphql")) return Response.json({ errors: [{ message: "no" }] });
    if (String(url).endsWith("/approvals")) return Response.json({ handle: "h/1" }, { status: 201 });
    if (init.method === "DELETE") return new Response(null, { status: 204 });
    return Response.json({}, { status: 403 });
  };
  const client = await FoundgineClient.create({ baseUrl: "https://f.test", token: "tok", fetch });
  const { handle } = await client.gateway.requestApproval([{ entityId: 1, kind: "Create" }]);
  await assert.rejects(client.gateway.executeApproved(handle), (e) => e instanceof FoundgineHttpError && e.status === 403);
  await client.gateway.revoke(handle);
  assert.equal((await client.graphql.execute("mutation { x }", { a: 1 })).errors[0].message, "no");
  assert.deepEqual(calls.map((c) => c.slice(0, 2)), [
    ["POST", "https://f.test/foundgine/mutations/approvals"],
    ["POST", "https://f.test/foundgine/mutations/approvals/h%2F1/execute"],
    ["DELETE", "https://f.test/foundgine/mutations/approvals/h%2F1"],
    ["POST", "https://f.test/graphql"],
  ]);
  assert.ok(calls.every((c) => c[2] === "Bearer tok" && c[3] === "manual"));
});
