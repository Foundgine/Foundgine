"""SHA256SUMS of a generated tree: one line `<sha256>  <relative path>` per file, sorted, line endings normalised."""

from __future__ import annotations

import hashlib

NAME = "SHA256SUMS"


def norm(data: bytes) -> bytes:
    return data.replace(b"\r\n", b"\n")  # tolerate Windows checkouts


def sums(files: dict[str, bytes]) -> bytes:
    """Content of SHA256SUMS for `files` (relative path -> bytes); the SHA256SUMS file itself is never listed."""
    return "".join(
        f"{hashlib.sha256(norm(data)).hexdigest()}  {rel}\n"
        for rel, data in sorted(files.items())
        if rel != NAME
    ).encode("utf-8")
