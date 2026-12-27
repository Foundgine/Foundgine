"""Clients for Foundgine's gateway HTTP routes and a GraphQL endpoint. Mirrors ``gateway.ts``."""

from __future__ import annotations

import json
from typing import Any
from urllib.parse import quote

import httpx

from ._http import join_url, resolve_token
from .errors import FoundgineError
from .http import TokenProvider, ensure_success


async def _send(
    http: httpx.AsyncClient, token: TokenProvider, method: str, url: str, body: Any = None
) -> dict[str, Any]:
    headers = {"Accept": "application/json"}
    bearer = await resolve_token(token)
    if bearer:
        headers["Authorization"] = f"Bearer {bearer}"
    content: str | None = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        content = json.dumps(body)
    try:
        response = await http.request(method, url, headers=headers, content=content)
    except httpx.TransportError as exc:
        raise FoundgineError("The request failed before an HTTP response was received") from exc
    await ensure_success(response)
    if response.status_code == 204 or not response.text.strip():
        return {}
    try:
        value = json.loads(response.text)
    except ValueError as exc:
        raise FoundgineError("The server returned invalid JSON") from exc
    if not isinstance(value, dict):
        raise FoundgineError("The server returned a non-object JSON response")
    return value


class GatewayClient:
    """Gateway HTTP routes. Mutations are changed only through an approval.

    For two-person approval use two clients with different tokens: one calls :meth:`request_approval`,
    the other :meth:`execute_approved`.
    """

    def __init__(
        self, base_url: str, http_client: httpx.AsyncClient, token: TokenProvider = None, path: str = "/foundgine"
    ) -> None:
        self._url = join_url(base_url, path)
        self._http = http_client
        self._token = token

    async def read(self, request: dict[str, Any]) -> dict[str, Any]:
        return await _send(self._http, self._token, "POST", f"{self._url}/read", request)

    async def dry_run(self, operations: list[dict[str, Any]]) -> dict[str, Any]:
        return await _send(
            self._http, self._token, "POST", f"{self._url}/mutations/dry-run", {"operations": operations}
        )

    async def request_approval(self, operations: list[dict[str, Any]]) -> dict[str, Any]:
        """Returns ``handle``, ``expiresAt`` and ``planFingerprint``."""
        return await _send(
            self._http, self._token, "POST", f"{self._url}/mutations/approvals", {"operations": operations}
        )

    async def execute_approved(self, handle: str) -> dict[str, Any]:
        return await _send(
            self._http, self._token, "POST", f"{self._url}/mutations/approvals/{quote(handle, safe='')}/execute"
        )

    async def revoke(self, handle: str) -> None:
        await _send(self._http, self._token, "DELETE", f"{self._url}/mutations/approvals/{quote(handle, safe='')}")


class GraphQLClient:
    """Posts to a host's GraphQL endpoint. GraphQL ``errors`` are returned as data, not raised."""

    def __init__(
        self, base_url: str, http_client: httpx.AsyncClient, token: TokenProvider = None, path: str = "/graphql"
    ) -> None:
        self._url = join_url(base_url, path)
        self._http = http_client
        self._token = token

    async def execute(
        self, query: str, variables: dict[str, Any] | None = None, operation_name: str | None = None
    ) -> dict[str, Any]:
        body: dict[str, Any] = {"query": query}
        if variables is not None:
            body["variables"] = variables
        if operation_name is not None:
            body["operationName"] = operation_name
        return await _send(self._http, self._token, "POST", self._url, body)
