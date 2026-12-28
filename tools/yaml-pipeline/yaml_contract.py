"""The YAML contract lives in the standalone generator (codegen/foundgine_codegen/contract.py); this re-exports it."""

import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[2] / "codegen"))
from foundgine_codegen.contract import *  # noqa: E402,F401,F403
from foundgine_codegen.contract import (  # noqa: E402,F401
    LIST_SECTIONS,
    SCALAR_SECRET,
    UniqueKeyLoader,
    error_codes,
    fingerprint,
    is_platform_document,
    load_with_includes,
    normalize,
    platform_errors,
    semantic_errors,
)
