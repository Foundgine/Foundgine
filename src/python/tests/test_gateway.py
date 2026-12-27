from __future__ import annotations

import pytest
from helpers import BASE, json_response, mock_http

from foundgine import FoundgineClient, FoundgineHttpError


async def test_gateway_approval_routes_and_token() -> None:
    http, calls = mock_http(
        lambda call: (
            json_response({"handle": "h/1", "planFingerprint": "fp"}, 201)
            if call.url.endswith("/approvals")
            else json_response({"planFingerprint": "fp"})
        )
    )
    client = FoundgineClient(BASE, "tok", http_client=http)
    ops = [{"entityId": 1, "kind": "Create"}]
    receipt = await client.gateway.request_approval(ops)
    await client.gateway.execute_approved(receipt["handle"])
    await client.gateway.revoke(receipt["handle"])
    assert [(c.method, c.url) for c in calls] == [
        ("POST", f"{BASE}/foundgine/mutations/approvals"),
        ("POST", f"{BASE}/foundgine/mutations/approvals/h%2F1/execute"),
        ("DELETE", f"{BASE}/foundgine/mutations/approvals/h%2F1"),
    ]
    assert calls[0].body == {"operations": ops}
    assert calls[0].headers["Authorization"] == "Bearer tok"


async def test_gateway_refusal_raises_and_graphql_errors_are_data() -> None:
    http, calls = mock_http(
        lambda call: (
            json_response({"errors": [{"message": "no"}]}) if call.url.endswith("/graphql") else json_response({}, 403)
        )
    )
    client = FoundgineClient(BASE, http_client=http)
    with pytest.raises(FoundgineHttpError) as refused:
        await client.gateway.execute_approved("abc")
    assert refused.value.status == 403
    result = await client.graphql.execute("mutation { x }", {"a": 1})
    assert result["errors"][0]["message"] == "no"
    assert calls[1].body == {"query": "mutation { x }", "variables": {"a": 1}}
