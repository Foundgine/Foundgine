#!/usr/bin/env python3
"""Drives the running Customer360 Temporal API and checks the federated result. Standard library only."""

import json, sys, time, urllib.error, urllib.request

API = sys.argv[1] if len(sys.argv) > 1 else "http://127.0.0.1:4800"
ANALYST, MANAGER = "dev-analyst-token", "dev-account-manager-token"
INTENT = "Show me customers with overdue invoices and open support tickets."


def call(method, path, token=None, body=None):
    request = urllib.request.Request(
        API + path,
        method=method,
        data=None if body is None else json.dumps(body).encode(),
    )
    request.add_header("Content-Type", "application/json")
    if token:
        request.add_header("Authorization", "Bearer " + token)
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            text = response.read()
            return response.status, json.loads(text) if text else None, response.headers
    except urllib.error.HTTPError as error:
        return error.code, None, error.headers


def expect(what, actual, expected):
    if actual != expected:
        sys.exit(f"FAIL {what}: expected {expected}, got {actual}")
    print(f"PASS {what}")


def submit(token, key):
    return call(
        "POST",
        "/federation/intents",
        token,
        {"businessKey": key, "intent": INTENT, "payload": {"asOf": "2026-12-11"}},
    )


key = f"e2e-{int(time.time())}"
expect("anonymous submission is refused", submit(None, key)[0], 401)
expect(
    "caller without finance.read is refused", submit(MANAGER, key + "-denied")[0], 403
)

status, _, headers = submit(ANALYST, key)
expect("analyst submission is accepted", status, 202)
location = headers["Location"]

deadline = time.time() + 90
while True:
    status, body, _ = call("GET", location, ANALYST)
    if status != 200:
        sys.exit(f"FAIL status request returned {status}")
    if body["status"] != "Running":
        break
    if time.time() > deadline:
        sys.exit("FAIL workflow did not finish within 90 seconds")
    time.sleep(1)

expect("workflow completes", body["status"], "Completed")
rows = body["rows"]
expect("at least one customer matches", len(rows) > 0, True)
for row in rows:
    expect(
        f"{row['CustomerNumber']} has overdue invoices (C# finance)",
        int(row["OverdueInvoiceCount"] or 0) > 0,
        True,
    )
    expect(
        f"{row['CustomerNumber']} has open tickets (C# support)",
        int(row["OpenTicketCount"] or 0) > 0,
        True,
    )
    expect(f"{row['CustomerNumber']} has a name (C# CRM)", bool(row["Name"]), True)
expect(
    "a caller with fewer claims cannot read the result",
    call("GET", location, MANAGER)[0],
    403,
)
print("All Temporal end-to-end checks passed.")
