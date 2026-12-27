import asyncio
import json
import os
import sys

from foundgine import FoundgineClient


async def main() -> int:
    base_url = os.environ.get("FOUNDGINE_BASE_URL")
    token = os.environ.get("FOUNDGINE_TOKEN")
    if not base_url or not token:
        print("Set FOUNDGINE_BASE_URL and FOUNDGINE_TOKEN.", file=sys.stderr)
        return 2

    root_entity = os.environ.get("FOUNDGINE_ROOT_ENTITY", "Customer")
    select_field = os.environ.get("FOUNDGINE_SELECT_FIELD", "Name")

    async with FoundgineClient(base_url, token=lambda: os.environ.get("FOUNDGINE_TOKEN")) as client:
        tools = await client.list_capabilities()
        names = {tool.name for tool in tools}
        print("Available tools:", ", ".join(sorted(names)))

        required = "foundgine_query_semantic"
        if required not in names:
            print(f"The host does not expose {required}; no request was made.", file=sys.stderr)
            return 3

        intent = {
            "rootEntity": root_entity,
            "selections": [{"field": select_field}],
            "limit": 10,
        }
        result = await client.execute(required, {"intentJson": json.dumps(intent)})
        if result.is_error:
            print("The host rejected the tool call:", result.content, file=sys.stderr)
            return 4

        output = result.structured_content if result.structured_content is not None else result.content
        print(json.dumps(output, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
