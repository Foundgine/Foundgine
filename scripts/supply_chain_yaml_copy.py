"""The copy of each generated Advanced Supply Chain file that belongs to the YAML samples."""

import re
from pathlib import Path


def with_yaml_copies(expected: dict[Path, str]) -> dict[Path, str]:
    result = dict(expected)
    for path, content in expected.items():
        target = Path(
            path.as_posix()
            .replace(
                "Foundgine.SupplyChain.Advanced/",
                "Foundgine.SupplyChain.Advanced.Yaml/",
            )
            .replace(
                "foundgine-supply-chain-advanced/",
                "foundgine-supply-chain-advanced-yaml/",
            )
            .replace("supplychain/advanced/", "supplychain/advanced/yaml/")
        )
        content = re.sub(
            r"Foundgine\.SupplyChain\.Advanced(?!\.Yaml)",
            "Foundgine.SupplyChain.Advanced.Yaml",
            content,
        )
        result[target] = re.sub(
            r"supplychain\.advanced(?!\.yaml)", "supplychain.advanced.yaml", content
        )
    return result
