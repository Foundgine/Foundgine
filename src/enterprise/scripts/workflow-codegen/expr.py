"""Parse-only validator for the plan expression language (docs/workflow-execution-contract.md, "Expressions").

Runtimes (Java, C#) evaluate expressions; the generator proves that each one parses and reports the roots it reads.
Lexical rules are ASCII-only and mirror Expr.java.

    expr    := or ('?' expr ':' expr)?
    or      := and ('||' and)*          and := eq ('&&' eq)*
    eq      := rel (('==' | '!=') rel)* rel := add (('<' | '<=' | '>' | '>=') add)*
    add     := unary ('+' unary)*       unary := '!' unary | primary
    primary := number | 'string' | true | false | null | '(' expr ')' | func '(' args ')' | root ('.' name)*
"""
from __future__ import annotations

ROOTS = ("input", "steps", "state", "failure", "args", "signal", "item", "workflow")
FUNCTIONS = {"blank": (1, 1), "size": (1, 1), "coalesce": (1, None)}


class ExprError(Exception):
    pass


def _digit(c): return "0" <= c <= "9"
def _id_start(c): return ("a" <= c <= "z") or ("A" <= c <= "Z") or c == "_"


class _P:
    def __init__(self, text):
        self.s, self.i, self.roots = text, 0, set()

    def fail(self, m): raise ExprError(f"{m} at offset {self.i} in '{self.s}'")

    def ws(self):
        while self.i < len(self.s) and self.s[self.i] in " \t\r\n": self.i += 1

    def peek(self, t):
        self.ws(); return self.s.startswith(t, self.i)

    def eat(self, t):
        if self.peek(t): self.i += len(t); return True
        return False

    def expect(self, t):
        if not self.eat(t): self.fail(f"'{t}' expected")

    def expr(self):
        self.or_()
        if self.peek("?"):
            self.i += 1; self.expr(); self.expect(":"); self.expr()

    def or_(self):
        self.and_()
        while self.eat("||"): self.and_()

    def and_(self):
        self.eq()
        while self.eat("&&"): self.eq()

    def eq(self):
        self.rel()
        while self.eat("==") or self.eat("!="): self.rel()

    def rel(self):
        self.add()
        while self.eat("<=") or self.eat(">=") or (self.peek("<") and self.eat("<")) or (self.peek(">") and self.eat(">")): self.add()

    def add(self):
        self.unary()
        while self.peek("+") and self.eat("+"): self.unary()

    def unary(self):
        if self.peek("!") and not self.peek("!="): self.i += 1; self.unary(); return
        self.primary()

    def primary(self):
        self.ws()
        if self.i >= len(self.s): self.fail("unexpected end")
        c = self.s[self.i]
        if c == "(":
            self.i += 1; self.expr(); self.expect(")"); return
        if c == "'":
            self.i += 1
            while True:
                if self.i >= len(self.s): self.fail("unterminated string")
                ch = self.s[self.i]
                if ch == "\\": self.i += 2; continue
                self.i += 1
                if ch == "'": return
        if _digit(c) or (c == "-" and self.i + 1 < len(self.s) and _digit(self.s[self.i + 1])):
            self.i += 1
            while self.i < len(self.s) and _digit(self.s[self.i]): self.i += 1
            if self.i + 1 < len(self.s) and self.s[self.i] == "." and _digit(self.s[self.i + 1]):
                self.i += 1
                while self.i < len(self.s) and _digit(self.s[self.i]): self.i += 1
            return
        if not _id_start(c): self.fail(f"unexpected '{c}'")
        start = self.i
        while self.i < len(self.s) and (_id_start(self.s[self.i]) or _digit(self.s[self.i])): self.i += 1
        word = self.s[start:self.i]
        if word in ("true", "false", "null"): return
        if self.peek("("):
            if word not in FUNCTIONS: self.fail(f"unknown function '{word}'")
            self.i += 1
            n = 0
            if not self.peek(")"):
                while True:
                    self.expr(); n += 1
                    if not self.eat(","): break
            self.expect(")")
            lo, hi = FUNCTIONS[word]
            if n < lo or (hi is not None and n > hi): self.fail(f"{word}() takes {lo}{'' if hi == lo else '+'} argument(s)")
            return
        if word not in ROOTS: self.fail(f"unknown name '{word}' (roots: {', '.join(ROOTS)})")
        self.roots.add(word)
        path = [word]
        while self.i < len(self.s) and self.s[self.i] == ".":
            self.i += 1
            if self.i >= len(self.s) or not _id_start(self.s[self.i]): self.fail("name expected after '.'")
            st = self.i
            while self.i < len(self.s) and (_id_start(self.s[self.i]) or _digit(self.s[self.i])): self.i += 1
            path.append(self.s[st:self.i])
        self.paths.append(path)

    paths: list


def parse(text: str):
    """Returns (roots read, paths read). Raises ExprError."""
    if not isinstance(text, str) or not text.strip(): raise ExprError("expression must be a non-empty string")
    p = _P(text); p.paths = []
    p.expr(); p.ws()
    if p.i != len(text): p.fail("unexpected trailing input")
    return p.roots, p.paths
