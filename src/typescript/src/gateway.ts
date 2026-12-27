import { FoundgineError } from "./errors.js";
import { encodePathSegment, ensureSuccess, joinUrl, resolveToken, type FetchLike, type TokenProvider } from "./http.js";

export interface ApprovalReceipt { readonly handle: string; readonly expiresAt: string; readonly planFingerprint: string }

async function send(fetchLike: FetchLike, token: TokenProvider, method: string, url: string, body?: unknown): Promise<Record<string, unknown>> {
  const headers = new Headers({ Accept: "application/json" });
  const bearer = await resolveToken(token);
  if (bearer) headers.set("Authorization", `Bearer ${bearer}`);
  if (body !== undefined) headers.set("Content-Type", "application/json");
  // Redirects are not followed, so a mutation is never replayed against another address.
  const response = await fetchLike(url, { method, headers, redirect: "manual", ...(body !== undefined ? { body: JSON.stringify(body) } : {}) });
  await ensureSuccess(response);
  const text = response.status === 204 ? "" : await response.text();
  if (!text.trim()) return {};
  let value: unknown;
  try { value = JSON.parse(text) as unknown; }
  catch { throw new FoundgineError("The server returned invalid JSON"); }
  if (!value || typeof value !== "object" || Array.isArray(value)) throw new FoundgineError("The server returned a non-object JSON response");
  return value as Record<string, unknown>;
}

/**
 * Gateway HTTP routes. Data changes only through an approval. For two-person approval use two clients with
 * different tokens: one calls requestApproval, the other executeApproved.
 */
export class GatewayClient {
  readonly #url: string;
  readonly #fetch: FetchLike;
  readonly #token: TokenProvider;
  constructor(baseUrl: string, fetchLike: FetchLike, token?: TokenProvider, path = "/foundgine") {
    this.#url = joinUrl(baseUrl, path);
    this.#fetch = fetchLike;
    this.#token = token;
  }
  read(request: Record<string, unknown>): Promise<Record<string, unknown>> {
    return send(this.#fetch, this.#token, "POST", `${this.#url}/read`, request);
  }
  dryRun(operations: readonly Record<string, unknown>[]): Promise<Record<string, unknown>> {
    return send(this.#fetch, this.#token, "POST", `${this.#url}/mutations/dry-run`, { operations });
  }
  async requestApproval(operations: readonly Record<string, unknown>[]): Promise<ApprovalReceipt> {
    return await send(this.#fetch, this.#token, "POST", `${this.#url}/mutations/approvals`, { operations }) as unknown as ApprovalReceipt;
  }
  executeApproved(handle: string): Promise<Record<string, unknown>> {
    return send(this.#fetch, this.#token, "POST", `${this.#url}/mutations/approvals/${encodePathSegment(handle)}/execute`);
  }
  async revoke(handle: string): Promise<void> {
    await send(this.#fetch, this.#token, "DELETE", `${this.#url}/mutations/approvals/${encodePathSegment(handle)}`);
  }
}

/** Posts to a host's GraphQL endpoint. GraphQL errors are returned as data, not thrown. */
export class GraphQLClient {
  readonly #url: string;
  readonly #fetch: FetchLike;
  readonly #token: TokenProvider;
  constructor(baseUrl: string, fetchLike: FetchLike, token?: TokenProvider, path = "/graphql") {
    this.#url = joinUrl(baseUrl, path);
    this.#fetch = fetchLike;
    this.#token = token;
  }
  execute(query: string, variables?: Record<string, unknown>, operationName?: string): Promise<Record<string, unknown>> {
    return send(this.#fetch, this.#token, "POST", this.#url, {
      query, ...(variables !== undefined ? { variables } : {}), ...(operationName !== undefined ? { operationName } : {}),
    });
  }
}
