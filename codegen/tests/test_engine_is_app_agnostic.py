"""The shared generators must not know which applications they generate."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

CODEGEN = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(CODEGEN))
from foundgine_codegen import discovery  # noqa: E402


class AppAgnosticEngine(unittest.TestCase):
    def test_no_shared_generator_or_template_names_a_sample(self):
        shared = [
            *CODEGEN.glob("generate*.py"),
            *(CODEGEN / "foundgine_codegen").glob("*.py"),
            *(CODEGEN / "templates" / "hooks").glob("*.tmpl"),
        ]
        names = [s.name for s in discovery.discover()]
        found = [
            f"{path.name}: {name}"
            for path in shared
            for name in names
            if name.lower() in path.read_text(encoding="utf-8").lower()
        ]
        self.assertEqual([], found)


if __name__ == "__main__":
    unittest.main()
