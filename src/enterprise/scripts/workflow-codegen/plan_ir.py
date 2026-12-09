"""Validate a native workflow plan and normalize it to the execution IR (docs/workflow-execution-contract.md).

The IR is what every runtime interprets: durations are milliseconds, named retry policies are inlined, defaults are
filled and node keys are fixed. All semantic errors are reported here, at generation time, never at replay time.
"""
from __future__ import annotations

import re

import expr as exprlib

IDENT = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")
DURATION = re.compile(r"^(\d+)(ms|s|m|h|d)$")
UNIT_MS = {"ms": 1, "s": 1000, "m": 60_000, "h": 3_600_000, "d": 86_400_000}
PARENT_CLOSE = {"terminate", "abandon", "requestCancel"}
ID_REUSE = {"allowDuplicate", "allowDuplicateFailedOnly", "rejectDuplicate", "terminateIfRunning"}

# kind -> (required keys, optional keys); id, status and when are allowed on every node.
COMMON = {"kind", "id", "status", "when"}
KEYS = {
    "activity": ({"activity", "taskQueue", "timeout"}, {"input", "retry", "into", "detached", "bestEffort"}),
    "childWorkflow": ({"workflow", "taskQueue", "parentClosePolicy", "idReusePolicy"}, {"workflowId", "input", "into", "timeout"}),
    "try": ({"body", "catch"}, set()),
    "if": ({"cond", "then"}, {"else"}),
    "wait": ({"condition", "timeout"}, {"onTimeout", "into"}),
    "loop": ({"counter", "maxIterations", "body"}, {"onExhausted"}),
    "parallel": ({"branches"}, set()),
    "fanOut": ({"items", "activity", "taskQueue", "timeout", "into"}, {"input", "retry"}),
    "set": ({"state"}, set()),
    "return": ({"value"}, set()),
    "fail": ({"type", "message"}, {"nonRetryable"}),
    "call": ({"hook"}, {"args", "into"}),
    "invoke": ({"procedure"}, {"args"}),
}
EXPR_KEYS = {"when", "cond", "condition", "maxIterations", "items"}


class PlanError(Exception):
    pass


def req(ok, msg):
    if not ok: raise PlanError(msg)


def duration_ms(value, where):
    m = DURATION.match(value) if isinstance(value, str) else None
    req(m, f"{where}: duration must look like 30s, 5m, 2h, 30d or 250ms (got {value!r})")
    return int(m.group(1)) * UNIT_MS[m.group(2)]


class Ctx:
    """What is in scope at one point of a plan."""

    def __init__(self, wf, roots):
        self.wf, self.roots = wf, set(roots)
        self.statuses = set(wf["status"]["values"])
        self.intos: set[str] = set()
        self.state_keys = set(wf.get("state", {}))
        self.hooks = set(wf.get("hooks", []))
        self.procedures = wf.get("procedures", {})
        self.in_parallel = False

    def child(self, add=(), drop=()):
        c = Ctx.__new__(Ctx); c.__dict__.update(self.__dict__)
        c.roots = (self.roots | set(add)) - set(drop)
        return c


def check_expr(text, where, ctx):
    try:
        roots, paths = exprlib.parse(text)
    except exprlib.ExprError as exc:
        raise PlanError(f"{where}: {exc}") from exc
    for r in roots:
        req(r in ctx.roots, f"{where}: '{r}' is not available here (in scope: {', '.join(sorted(ctx.roots))})")
    for p in paths:
        if p[0] == "steps" and len(p) > 1:
            req(p[1] in ctx.intos, f"{where}: steps.{p[1]} is read before any step stores it (into: {p[1]})")
        if p[0] == "state" and len(p) > 1:
            req(p[1] in ctx.state_keys, f"{where}: state.{p[1]} is not declared in state:")
        if p[0] == "failure" and len(p) > 1:
            req(p[1] in {"reason", "type"}, f"{where}: failure has only reason and type")
    return text


def template(value, where, ctx):
    """Whole-string ${expr} is an expression; every other string and scalar is a literal."""
    if isinstance(value, str) and value.startswith("${"):
        req(value.endswith("}"), f"{where}: '${{' expression must end with '}}'")
        return {"$expr": check_expr(value[2:-1], where, ctx)}
    if isinstance(value, dict): return {k: template(v, f"{where}.{k}", ctx) for k, v in value.items()}
    if isinstance(value, list): return [template(v, f"{where}[{i}]", ctx) for i, v in enumerate(value)]
    return value


def retry(value, where, wf):
    if value is None: return None
    if isinstance(value, str):
        req(value in wf.get("retryPolicies", {}), f"{where}: unknown retry policy '{value}'")
        value = wf["retryPolicies"][value]
    req(isinstance(value, dict), f"{where}: retry must be a policy name or an object")
    req(set(value) <= {"initialInterval", "backoffCoefficient", "maximumInterval", "maximumAttempts", "doNotRetry"}, f"{where}: unknown retry key")
    req(isinstance(value.get("maximumAttempts"), int) and value["maximumAttempts"] >= 0, f"{where}: maximumAttempts is required (0 means unlimited)")
    bc = value.get("backoffCoefficient")
    req(bc is None or (isinstance(bc, (int, float)) and bc >= 1), f"{where}: backoffCoefficient must be >= 1")
    dnr = value.get("doNotRetry", [])
    req(isinstance(dnr, list) and all(isinstance(x, str) and x for x in dnr), f"{where}: doNotRetry must be a list of failure types")
    return {
        "initialIntervalMs": duration_ms(value["initialInterval"], where) if "initialInterval" in value else None,
        "backoffCoefficient": float(bc) if bc is not None else None,
        "maximumIntervalMs": duration_ms(value["maximumInterval"], where) if "maximumInterval" in value else None,
        "maximumAttempts": value["maximumAttempts"],
        "doNotRetry": list(dnr),
    }


def steps(nodes, where, ctx, ids):
    req(isinstance(nodes, list) and nodes, f"{where}: expected a non-empty list of steps")
    return [node(n, f"{where}[{i}]", ctx, ids) for i, n in enumerate(nodes)]


def node(n, where, ctx, ids):
    req(isinstance(n, dict) and n.get("kind") in KEYS, f"{where}: kind must be one of {sorted(KEYS)}")
    kind = n["kind"]
    required, optional = KEYS[kind]
    req(required <= set(n), f"{where}: {kind} requires {sorted(required - set(n))}")
    unknown = set(n) - COMMON - required - optional
    req(not unknown, f"{where}: {kind} has unknown keys {sorted(unknown)}")
    out = {"kind": kind, "id": n.get("id"), "status": n.get("status"), "when": None}
    if n.get("id") is not None:
        req(isinstance(n["id"], str) and IDENT.match(n["id"]), f"{where}: id must be an identifier")
        req(n["id"] not in ids, f"{where}: duplicate step id {n['id']}")
        ids.add(n["id"])
    if n.get("status") is not None:
        req(n["status"] in ctx.statuses, f"{where}: status '{n['status']}' is not declared in status.values")
    if "when" in n: out["when"] = check_expr(n["when"], f"{where}.when", ctx)

    def into(name):
        if name is not None:
            req(isinstance(name, str) and IDENT.match(name), f"{where}: into must be an identifier")
            ctx.intos.add(name)
        return name

    if kind == "activity":
        out.update(activity=n["activity"], taskQueue=n["taskQueue"], timeoutMs=duration_ms(n["timeout"], where + ".timeout"),
                   input=template(n.get("input"), where + ".input", ctx), retry=retry(n.get("retry"), where + ".retry", ctx.wf),
                   detached=bool(n.get("detached", False)), bestEffort=bool(n.get("bestEffort", False)))
        req(not (out["bestEffort"] and n.get("into")), f"{where}: a bestEffort activity cannot store a result")
        out["into"] = into(n.get("into"))
    elif kind == "childWorkflow":
        req(n["parentClosePolicy"] in PARENT_CLOSE, f"{where}: parentClosePolicy must be one of {sorted(PARENT_CLOSE)}")
        req(n["idReusePolicy"] in ID_REUSE, f"{where}: idReusePolicy must be one of {sorted(ID_REUSE)}")
        out.update(workflow=n["workflow"], taskQueue=n["taskQueue"], workflowId=template(n.get("workflowId"), where + ".workflowId", ctx),
                   input=template(n.get("input"), where + ".input", ctx), parentClosePolicy=n["parentClosePolicy"],
                   idReusePolicy=n["idReusePolicy"], timeoutMs=duration_ms(n["timeout"], where) if "timeout" in n else None)
        out["into"] = into(n.get("into"))
    elif kind == "try":
        out["body"] = steps(n["body"], where + ".body", ctx, ids)
        out["catch"] = steps(n["catch"], where + ".catch", ctx.child(add={"failure"}), ids)
    elif kind == "if":
        out["cond"] = check_expr(n["cond"], where + ".cond", ctx)
        out["then"] = steps(n["then"], where + ".then", ctx, ids)
        out["else"] = steps(n["else"], where + ".else", ctx, ids) if "else" in n else []
    elif kind == "wait":
        out["condition"] = check_expr(n["condition"], where + ".condition", ctx)
        if n["timeout"] == "none":
            req("onTimeout" not in n, f"{where}: a wait with timeout: none cannot have onTimeout")
            out["timeoutMs"] = None
        else:
            out["timeoutMs"] = duration_ms(n["timeout"], where + ".timeout")
        out["onTimeout"] = steps(n["onTimeout"], where + ".onTimeout", ctx, ids) if "onTimeout" in n else []
        out["into"] = into(n.get("into"))
    elif kind == "loop":
        c = n["counter"]
        req(isinstance(c, str) and IDENT.match(c) and c in ctx.state_keys, f"{where}: counter must be declared in state:")
        out["counter"] = c
        out["maxIterations"] = check_expr(n["maxIterations"], where + ".maxIterations", ctx)
        out["body"] = steps(n["body"], where + ".body", ctx, ids)
        out["onExhausted"] = steps(n["onExhausted"], where + ".onExhausted", ctx, ids) if "onExhausted" in n else []
    elif kind == "parallel":
        req(isinstance(n["branches"], list) and len(n["branches"]) >= 2, f"{where}: parallel needs at least two branches")
        inner = ctx.child(); inner.in_parallel = True
        out["branches"] = [steps(b, f"{where}.branches[{i}]", inner, ids) for i, b in enumerate(n["branches"])]
        for i, b in enumerate(out["branches"]):
            req(not has_terminal(b), f"{where}.branches[{i}]: return/fail is not allowed inside a parallel branch")
    elif kind == "fanOut":
        req(not ctx.in_parallel, f"{where}: fanOut is not allowed inside parallel")
        out["items"] = check_expr(n["items"], where + ".items", ctx)
        each = ctx.child(add={"item"})
        out.update(activity=n["activity"], taskQueue=template(n["taskQueue"], where + ".taskQueue", each),
                   timeoutMs=duration_ms(n["timeout"], where + ".timeout"), input=template(n.get("input"), where + ".input", each),
                   retry=retry(n.get("retry"), where + ".retry", ctx.wf))
        out["into"] = into(n["into"])
    elif kind == "set":
        req(isinstance(n["state"], dict) and n["state"], f"{where}: state must be a non-empty map")
        for k in n["state"]: req(k in ctx.state_keys, f"{where}: state.{k} is not declared in state:")
        out["state"] = {k: template(v, f"{where}.state.{k}", ctx) for k, v in n["state"].items()}
    elif kind == "return":
        req(not ctx.in_parallel, f"{where}: return is not allowed inside parallel")
        out["value"] = template(n["value"], where + ".value", ctx)
    elif kind == "fail":
        out.update(type=n["type"], message=template(n["message"], where + ".message", ctx), nonRetryable=bool(n.get("nonRetryable", True)))
    elif kind == "call":
        req(n["hook"] in ctx.hooks, f"{where}: hook '{n['hook']}' is not declared in hooks:")
        out.update(hook=n["hook"], args=template(n.get("args"), where + ".args", ctx))
        out["into"] = into(n.get("into"))
    elif kind == "invoke":
        p = ctx.procedures.get(n["procedure"])
        req(p is not None, f"{where}: unknown procedure '{n['procedure']}'")
        args = n.get("args", {})
        req(set(args) == set(p.get("params", [])), f"{where}: args must be exactly {sorted(p.get('params', []))}")
        out.update(procedure=n["procedure"], args=template(args, where + ".args", ctx))
    return out


def has_terminal(nodes):
    for n in nodes:
        if n["kind"] in ("return", "fail", "invoke"): return True
        for key in ("body", "catch", "then", "else", "onTimeout", "onExhausted"):
            if key in n and has_terminal(n[key]): return True
        if n["kind"] == "parallel" and any(has_terminal(b) for b in n["branches"]): return True
    return False


def normalize(wf, contract_names, path):
    """Validate one native workflow and return its IR."""
    where = f"{path}:{wf.get('name', '<unnamed>')}"
    for key in ("name", "domain", "taskQueue", "input", "result", "status", "steps"):
        req(key in wf, f"{where}: '{key}' is required for a native plan")
    req(IDENT.match(wf["name"]), f"{where}: name must be an identifier")
    for key in ("input", "result"):
        req(wf[key] in contract_names, f"{where}: {key} {wf[key]} is not a record in Contracts.java or a declared nested Java type")
    st = wf["status"]
    req(isinstance(st, dict) and st.get("initial") in st.get("values", []) and len(set(st["values"])) == len(st["values"]), f"{where}: status needs initial and unique values containing it")
    state = wf.get("state", {})
    req(isinstance(state, dict) and all(IDENT.match(k) for k in state), f"{where}: state must map identifiers to literals")
    req(all(not (isinstance(v, str) and v.startswith("${")) for v in state.values()), f"{where}: state defaults must be literals")
    ctx = Ctx(wf, {"input", "steps", "state", "workflow"})
    ids: set[str] = set()
    ir = {"name": wf["name"], "domain": wf["domain"], "taskQueue": wf["taskQueue"], "input": wf["input"], "result": wf["result"],
          "status": {"initial": st["initial"], "values": list(st["values"])}, "state": dict(state), "hooks": sorted(wf.get("hooks", []))}
    ir["procedures"] = {}
    for name, p in wf.get("procedures", {}).items():
        req(IDENT.match(name), f"{where}: procedure name must be an identifier")
        params = p.get("params", [])
        ir["procedures"][name] = {"params": list(params), "steps": steps(p["steps"], f"{where}.procedures.{name}", ctx.child(add={"args"}), ids)}
    ir["signals"] = {}
    handler_intos: set[str] = set()
    for name, s in wf.get("signals", {}).items():
        req(s.get("input") in contract_names, f"{where}: signal {name} needs an input type that exists in the Java or C# contracts")
        # A handler sees only what it stores itself (a call's result), never the plan's steps.
        sc = ctx.child(add={"signal"}); sc.intos = set()
        body = steps(s["handler"], f"{where}.signals.{name}", sc, set())
        handler_intos |= sc.intos
        req(all(x["kind"] in ("if", "set", "call") for x in flatten(body)), f"{where}: signal {name} handler may only use if, set and call")
        ir["signals"][name] = {"input": s["input"], "handler": body}
    ir["queries"] = {}
    for name, q in wf.get("queries", {}).items():
        req(q.get("type") and q.get("source"), f"{where}: query {name} needs type and source")
        ir["queries"][name] = {"type": q["type"], "source": check_expr(q["source"], f"{where}.queries.{name}", ctx.child(drop={"steps"}))}
    ir["steps"] = steps(wf["steps"], f"{where}.steps", ctx, ids)
    clash = handler_intos & ctx.intos
    req(not clash, f"{where}: signal handlers and the plan store the same step names {sorted(clash)}; a handler runs between plan steps and would overwrite them")
    return ir


def flatten(nodes):
    for n in nodes:
        yield n
        for key in ("body", "catch", "then", "else", "onTimeout", "onExhausted"):
            if key in n: yield from flatten(n[key])
