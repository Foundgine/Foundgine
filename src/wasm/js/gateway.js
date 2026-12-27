// Gateway HTTP routes and GraphQL. Requests are built in the Rust core; this file does the host side.
// Redirects are not followed, so a mutation is never replayed against another address.

import { FoundgineError } from "./errors.js";
import { call, core, resolveToken, send } from "./runtime.js";

async function run(fetchImpl, token, build) {
  const bearer = await resolveToken(token);
  const request = JSON.parse(call(() => build(bearer)));
  const response = await send(fetchImpl, request, undefined, "manual");
  if (response.status < 200 || response.status >= 300) {
    call(() => core().parseEmptyResponse(JSON.stringify(response)));
  }
  if (response.status === 204 || !response.body.trim()) return {};
  let value;
  try { value = JSON.parse(response.body); } catch { throw new FoundgineError("The server returned invalid JSON"); }
  if (!value || typeof value !== "object" || Array.isArray(value)) throw new FoundgineError("The server returned a non-object JSON response");
  return value;
}

export class GatewayClient {
  #routes;
  #fetch;
  #token;
  constructor(routes, fetchImpl, token) {
    this.#routes = routes;
    this.#fetch = fetchImpl;
    this.#token = token;
  }
  #run(build) { return run(this.#fetch, this.#token, build); }
  read(request) { return this.#run((t) => this.#routes.readRequest(JSON.stringify(request), t)); }
  dryRun(operations) { return this.#run((t) => this.#routes.dryRunRequest(JSON.stringify(operations), t)); }
  requestApproval(operations) { return this.#run((t) => this.#routes.approvalRequest(JSON.stringify(operations), t)); }
  executeApproved(handle) { return this.#run((t) => this.#routes.executeRequest(handle, t)); }
  async revoke(handle) { await this.#run((t) => this.#routes.revokeRequest(handle, t)); }
}

export class GraphQLClient {
  #routes;
  #fetch;
  #token;
  constructor(routes, fetchImpl, token) {
    this.#routes = routes;
    this.#fetch = fetchImpl;
    this.#token = token;
  }
  /** GraphQL `errors` are returned as data, not thrown. */
  execute(query, variables, operationName) {
    const json = variables === undefined ? undefined : JSON.stringify(variables);
    return run(this.#fetch, this.#token, (t) => this.#routes.graphqlRequest(query, json, operationName, t));
  }
}
