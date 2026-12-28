"""Structured diagnostics (spec 4.4). Codes are stable; messages are for people."""

from __future__ import annotations

from dataclasses import dataclass, field


@dataclass(frozen=True, order=True)
class Diagnostic:
    severity: str
    code: str
    location: str
    message: str

    def as_dict(self) -> dict:
        return {
            "severity": self.severity,
            "code": self.code,
            "location": self.location,
            "message": self.message,
        }

    def __str__(self) -> str:
        return f"{self.severity.upper()} {self.code} [{self.location}] {self.message}"


@dataclass
class Diagnostics:
    items: list[Diagnostic] = field(default_factory=list)

    def error(self, code: str, location: str, message: str) -> None:
        self.items.append(Diagnostic("error", code, location, message))

    def warning(self, code: str, location: str, message: str) -> None:
        self.items.append(Diagnostic("warning", code, location, message))

    @property
    def errors(self) -> list[Diagnostic]:
        return [d for d in self.items if d.severity == "error"]

    @property
    def ok(self) -> bool:
        return not self.errors

    def codes(self) -> set[str]:
        return {d.code for d in self.items}

    def error_codes(self) -> set[str]:
        return {d.code for d in self.errors}

    def sorted(self) -> list[Diagnostic]:
        return sorted(set(self.items))
