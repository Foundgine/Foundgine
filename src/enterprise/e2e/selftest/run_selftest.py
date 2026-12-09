#!/usr/bin/env python3
"""Run the E2E runner against one resettable mock server for healthy and broken scenarios."""
import importlib.util
import json
import subprocess
import sys
import threading
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOCK_PATH = ROOT / "e2e/selftest/mock_stack.py"
RUNNER = ROOT / "e2e/run.sh"
spec = importlib.util.spec_from_file_location("foundgine_e2e_mock", MOCK_PATH)
mock = importlib.util.module_from_spec(spec)
spec.loader.exec_module(mock)

CASES = [
    ("healthy stack", [], 0, "E2E_OK quoteId=3 tenant=acme"),
    ("missing reservation is rejected", ["MOCK_NO_RESERVE"], 1, "E2E_FAIL: expected reserved=5"),
    ("missing stock consumption is rejected", ["MOCK_NO_CONSUME"], 1, "E2E_FAIL: expected onHand=95 after shipping"),
]


def main():
    port = 18100
    base = f"http://127.0.0.1:{port}"
    server = mock.ReusableHTTPServer(("127.0.0.1", port), mock.H)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        for label, mode, expected_exit, expected_text in CASES:
            request = urllib.request.Request(base + "/__selftest/reset", data=json.dumps({"mode": mode}).encode(),
                                             headers={"Content-Type": "application/json"}, method="POST")
            with urllib.request.urlopen(request, timeout=3):
                pass
            env = __import__("os").environ.copy()
            env.update(KEYCLOAK_URL=base, CRM_URL=base, ERP_URL=base, TIMEOUT="15")
            result = subprocess.run(["bash", str(RUNNER)], cwd=ROOT, env=env, text=True,
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=35)
            if result.returncode != expected_exit or expected_text not in result.stdout:
                print(f"FAIL {label}: exit={result.returncode}, expected={expected_exit}")
                print(result.stdout)
                return 1
            print(f"PASS {label}", flush=True)
        print("E2E_SELFTEST_OK (1 healthy path, 2 regression scenarios)", flush=True)
        return 0
    finally:
        # The serving thread is daemonized; closing the listener avoids blocking CI teardown.
        server.server_close()


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (OSError, RuntimeError, subprocess.TimeoutExpired) as exc:
        print(f"E2E_SELFTEST_FAIL: {exc}", file=sys.stderr)
        raise SystemExit(1)
