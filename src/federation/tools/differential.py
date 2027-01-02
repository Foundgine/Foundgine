#!/usr/bin/env python3
"""Differential test: run the Java and C# `ask` commands over a corpus of intents and require byte-identical output.

The shared Scenarios.yml proves the two implementations agree on the cases someone thought of. This corpus is for the
cases nobody did: line breaks, case, punctuation, unicode, merged clauses, the step limit, missing descriptions.

usage: differential.py --definitions DIR --java-classes DIR --csharp-dll FILE
Exit status 1 when any case differs.
"""

import argparse, itertools, os, shutil, subprocess, sys, tempfile

AS_OF = "2026-12-11"
CALLERS = ["analyst", "account-manager"]

INTENTS = [
    "Count invoices per customer.",
    "Count payments for each customer.",
    "Order customers by churn risk.",
    "Count customers per churn risk.",
    "Derive a score from customer churn risk.",
    "Find customers with invoices as a dev-tenant analyst.",
    "Show me customers with invoices as an admin.",
    "Show me customers with overdue invoices as of today.",
    # the shared scenarios
    "Show me customers at risk of churn.",
    "Show me customers at risk of churn who have overdue invoices and open support issues.",
    "Show me clients who owe money and have unresolved cases.",
    "Show me accounts with problems.",
    "Show me customers with overdue invoices.",
    "Show me customers with overdue invoices and serious support problems.",
    "Show me customers with unresolved cases.",
    "Show me suppliers with late shipments.",
    "Show me customers with overdue invoices or open tickets.",
    # whitespace and punctuation
    "Show me customers with overdue invoices,\nopen support issues",
    "Show me customers with overdue invoices,\r\nopen support issues",
    "Show me customers with overdue invoices;\topen support issues",
    "Show me customers with overdue invoices.\n\nOpen support issues?",
    "Show me customers\nwith overdue invoices\nand open support issues",
    "  Show   me   customers   with   overdue   invoices  ",
    "customers,overdue invoices,open support issues",
    "Show me customers with overdue invoices !!! open tickets",
    # case
    "SHOW ME CUSTOMERS WITH OVERDUE INVOICES",
    "show me Customers With Overdue Invoices And Open Support Issues",
    # tokens
    "Show me customers who've got overdue invoices",
    "Show me at-risk customers",
    "Show me customers with high-severity tickets",
    "Show me customers with 3 overdue invoices",
    "Show me customers with overdue invoices \u2764",
    "Show me customers with \uff4fverdue invoices",
    "Show me customers with overdue invoices \u0663",
    "Show me caf\u00e9 customers with overdue invoices",
    # structure
    "customers",
    "Show me customers",
    "Show me customers.",
    "Show me the customers who are at risk of churn",
    "Show me our customers that have overdue invoices",
    "Please list all my clients who have overdue invoices and who have unresolved cases",
    "customers with overdue invoices and overdue invoices",
    "customers with overdue invoices and unpaid invoices",
    "customers with overdue invoices open support issues",
    "customers with overdue invoices who owe money",
    "Show me customers and clients",
    "Show me account holders with open tickets",
    "Show me accounts",
    "Show me invoices",
    "Show me tickets that are open",
    "Show me customers with",
    "Show me customers with xyzzy",
    "and overdue invoices",
    "overdue invoices",
    "Show me customers who are at risk and have overdue invoices and have open tickets and have serious support problems",
    "Show me customers " + " and ".join(["with open tickets"] * 8),
    "Show me customers " + " and ".join(["with open tickets"] * 7),
    "Show me customers with overdue invoices or",
    "Show me customers or clients with overdue invoices",
    # rejected inputs (both must reject: only the exit status is compared)
    "",
    "   ",
    "x" * 2001,
]


def run(cmd):
    p = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8")
    return p.returncode, p.stdout


OLD_LINE = "  description: Debtors with unpaid invoices past their due date."

# (label, replacement line, expected finance description). Parity alone cannot catch a bug both ports share,
# so these assert the value YAML actually defines.
YAML_EDGES = [
    ("escaped backslash before n", '  description: "x\\\\ny"', "x\\ny"),
    (
        "apostrophe before a comment",
        "  description: Customer's data # note",
        "Customer's data",
    ),
    ("tab escape", '  description: "tab\\there"', "tab\there"),
    ("quoted hash is not a comment", '  description: "keep # this"', "keep # this"),
    ("doubled quote in single quotes", "  description: 'it''s # here'", "it's # here"),
    (
        "escaped quote then comment",
        '  description: "say \\"hi\\" # now" # note',
        'say "hi" # now',
    ),
]


def yaml_edges(a, java, cs):
    import json

    failures = 0
    for label, line, expected in YAML_EDGES:
        tree = tempfile.mkdtemp(prefix="federation-yaml-")
        shutil.rmtree(tree)
        shutil.copytree(a.definitions, tree)
        path = os.path.join(tree, "domains", "finance", "domain.yaml")
        text = open(path, encoding="utf-8").read()
        assert OLD_LINE in text
        open(path, "w", encoding="utf-8").write(text.replace(OLD_LINE, line))
        for name, cmd in (("java", java), ("c#", cs)):
            code, out = run(
                cmd
                + [
                    "ask",
                    tree,
                    "--caller",
                    "analyst",
                    "--as-of",
                    AS_OF,
                    "Show me accounts with problems",
                ]
            )
            try:
                options = [
                    o
                    for c in json.loads(out.strip().splitlines()[-1])[
                        "clarifications"
                    ]  # after the banner
                    for o in c["options"]
                    if o["domain"] == "finance"
                ]
                got = options[0]["description"]
            except Exception:
                got = f"<exit {code}>"
            if got != expected:
                failures += 1
                print(f"YAML {name:5} {label}: expected {expected!r} but was {got!r}")
        shutil.rmtree(tree, ignore_errors=True)
    # A byte-order mark must not change what loads or what the fingerprint is.
    plain = tempfile.mkdtemp(prefix="federation-bom-")
    shutil.rmtree(plain)
    shutil.copytree(a.definitions, plain)
    bom = tempfile.mkdtemp(prefix="federation-bom-")
    shutil.rmtree(bom)
    shutil.copytree(a.definitions, bom)
    for rel in ("domains/finance/model.yaml", "domains/crm/domain.yaml"):
        raw = open(os.path.join(bom, rel), "rb").read()
        open(os.path.join(bom, rel), "wb").write(b"\xef\xbb\xbf" + raw)
    argv = [
        "ask",
        "{}",
        "--caller",
        "analyst",
        "--as-of",
        AS_OF,
        "Show me customers with overdue invoices",
    ]
    outs = {}
    for name, cmd in (("java", java), ("c#", cs)):
        for tag, tree in (("plain", plain), ("bom", bom)):
            outs[(name, tag)] = run(cmd + [x.replace("{}", tree) for x in argv])
    for name in ("java", "c#"):
        if (
            outs[(name, "plain")][0] != 0
            or outs[(name, "bom")] != outs[(name, "plain")]
        ):
            failures += 1
            print(
                f"BOM  {name:5} output changed when files start with a byte-order mark: exit {outs[(name, 'bom')][0]}"
            )
    shutil.rmtree(plain, ignore_errors=True)
    shutil.rmtree(bom, ignore_errors=True)
    print(f"{len(YAML_EDGES)} yaml edge cases + BOM check, {failures} failure(s)")
    return failures


def yaml_limits(a, java, cs):
    """Malformed or hostile YAML must fail with a diagnostic (not crash), and legal nesting must still load."""

    def block(n):
        return (
            "deep:\n"
            + "".join("  " * (i + 1) + f"k{i}:\n" for i in range(n - 1))
            + "  " * n
            + "leaf: 1\n"
        )

    cases = [
        # (label, text appended to finance/domain.yaml or replacement line, must_fail, expected diagnostic fragment)
        ("block nesting 40 loads", block(40), False, None),
        ("block nesting 200 rejected", block(200), True, "nesting deeper"),
        ("flow nesting 40 loads", "deep: " + "[" * 40 + "]" * 40 + "\n", False, None),
        (
            "flow nesting 5000 rejected",
            "deep: " + "[" * 5000 + "]" * 5000 + "\n",
            True,
            "nesting deeper",
        ),
        (
            "flow map nesting 5000 rejected",
            "deep: " + "{a: " * 5000 + "1" + "}" * 5000 + "\n",
            True,
            "nesting deeper",
        ),
        ("unknown escape rejected", None, True, "escape"),
    ]
    failures = 0
    for label, text, must_fail, fragment in cases:
        tree = tempfile.mkdtemp(prefix="federation-limit-")
        shutil.rmtree(tree)
        shutil.copytree(a.definitions, tree)
        path = os.path.join(tree, "domains", "finance", "domain.yaml")
        original = open(path, encoding="utf-8").read()
        if text is None:
            updated = original.replace(OLD_LINE, '  description: "a\\qb"')
        else:
            updated = original.rstrip("\n") + "\n" + text
        assert updated != original
        open(path, "w", encoding="utf-8").write(updated)
        results = {}
        for name, cmd in (("java", java), ("c#", cs)):
            p = subprocess.run(
                cmd
                + [
                    "ask",
                    tree,
                    "--caller",
                    "analyst",
                    "--as-of",
                    AS_OF,
                    "Show me customers",
                ],
                capture_output=True,
                text=True,
                encoding="utf-8",
            )
            results[name] = p
            failed = p.returncode != 0
            diag = (p.stderr + p.stdout).lower()
            if failed != must_fail or (must_fail and fragment not in diag):
                failures += 1
                print(
                    f"LIMIT {name:5} {label}: exit {p.returncode}, {(p.stderr + p.stdout).strip()[:160]!r}"
                )
            elif not must_fail and "StackOverflow" in p.stderr:
                failures += 1
                print(f"LIMIT {name:5} {label}: stack overflow")
        if not must_fail and results["java"].stdout != results["c#"].stdout:
            failures += 1
            print(f"LIMIT parity {label}: outputs differ")
        shutil.rmtree(tree, ignore_errors=True)
    print(f"{len(cases)} yaml limit cases, {failures} failure(s)")
    return failures


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--definitions", required=True)
    ap.add_argument("--java-classes", required=True)
    ap.add_argument("--csharp-dll", required=True)
    a = ap.parse_args()

    java = ["java", "-cp", a.java_classes, "com.foundgine.federation.FederationCli"]
    cs = ["dotnet", a.csharp_dll]

    # A second definitions tree where one capability has no description (the optional field).
    nodesc = tempfile.mkdtemp(prefix="federation-nodesc-")
    shutil.rmtree(nodesc)
    shutil.copytree(a.definitions, nodesc)
    path = os.path.join(nodesc, "domains", "finance", "domain.yaml")
    lines = open(path, encoding="utf-8").read().split("\n")
    kept, dropped = [], 0
    for line in lines:
        if "Debtors with unpaid invoices past their due date." in line:
            dropped += 1
            continue
        kept.append(line)
    assert dropped == 1, "expected exactly one description to drop"
    open(path, "w", encoding="utf-8").write("\n".join(kept))

    cases = []
    for intent, caller in itertools.product(INTENTS, CALLERS):
        cases.append((a.definitions, intent, caller, None))
    for domain in [
        "crm",
        "finance",
        "support",
        "crm,finance",
        "finance,support",
        "crm,support",
    ]:
        for intent in INTENTS[:9]:
            cases.append((a.definitions, intent, "analyst", domain))
    for intent in [
        "Show me accounts with problems",
        "Show me customers with overdue invoices",
    ]:
        cases.append((nodesc, intent, "analyst", None))

    failures = 0
    for definitions, intent, caller, unavailable in cases:
        extra = ["--unavailable", unavailable] if unavailable else []
        argv = [
            "ask",
            definitions,
            "--caller",
            caller,
            "--as-of",
            AS_OF,
            *extra,
            intent,
        ]
        jc, jo = run(java + argv)
        cc, co = run(cs + argv)
        label = f"{caller:15} {('-' + unavailable) if unavailable else '':16} {definitions == nodesc and '[nodesc] ' or ''}{intent[:70]!r}"
        if (jc == 0) != (cc == 0):
            failures += 1
            print(f"DIFF exit  {label}: java={jc} c#={cc}")
        elif jc == 0 and jo != co:
            failures += 1
            print(
                f"DIFF out   {label}\n   java: {jo.strip()[:300]}\n   c#:   {co.strip()[:300]}"
            )
    shutil.rmtree(nodesc, ignore_errors=True)
    print(f"{len(cases)} cases, {failures} difference(s)")
    failures += yaml_edges(a, java, cs)
    failures += yaml_limits(a, java, cs)
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
