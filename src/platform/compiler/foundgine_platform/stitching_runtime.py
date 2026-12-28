"""Reference executor for stitching models (behaviour reference for adapters; not a production runtime).

Runs one concept of a stitching model against a caller-supplied `fetch(entity, select, filters, take) -> rows`.
The model is re-checked first (fingerprint and vocabulary references). Fragments run in wave order. Rules enforced:
- a fragment is bound to its parent through the link's join properties; bind `single` needs exactly one parent row,
  `first` uses the first, `map` sends the distinct parent values as a list filter (never more than the list limit);
- no parent rows means the child is not fetched and returns no rows;
- an internal join property (not a readable field) is requested from `fetch` so the join can be made, then removed:
  returned rows contain only the fragment's selected readable fields;
- every fetch is capped at the fragment's `take`.
Authorization, tenant isolation and claims belong to the adapter behind `fetch`; this executor never widens a select.
"""

from __future__ import annotations

from .composition import MAX_LIST_VALUES, check_stitching_model


class StitchingError(Exception):
    def __init__(self, code: str, message: str):
        super().__init__(f"{code}: {message}")
        self.code = code


def execute(model: dict, concept: str, selected, fetch) -> dict:
    problems = check_stitching_model(model)
    if problems:
        raise StitchingError(problems[0][0], problems[0][1])
    found = next(
        (c for c in model["composition"]["concepts"] if c["name"] == concept), None
    )
    if found is None:
        raise StitchingError("STITCHING_CONCEPT_UNKNOWN", f"No concept {concept!r}.")
    fragments = {f["id"]: f for f in found["fragments"]}
    needed: dict[str, set] = {
        fid: set() for fid in fragments
    }  # join properties each fragment's children read
    for f in fragments.values():
        if f.get("parent"):
            needed[f["parent"]].add(f["join"]["parentProperty"])
    raw: dict[str, list] = {}
    for wave in found["waves"]:
        for fid in wave:
            f = fragments[fid]
            filters = dict(f["filters"])
            if not f.get("parent"):
                filters[found["subject"]["selectedBy"]] = selected
            else:
                parent_rows, join = raw[f["parent"]], f["join"]
                if not parent_rows:
                    raw[fid] = []
                    continue
                values = []
                for row in parent_rows:
                    if row[join["parentProperty"]] not in values:
                        values.append(row[join["parentProperty"]])
                if f["bind"] == "single":
                    if len(parent_rows) != 1:
                        raise StitchingError(
                            "STITCHING_BIND_SINGLE",
                            f"{fid}: parent {f['parent']} returned "
                            f"{len(parent_rows)} rows, expected 1.",
                        )
                    filters[join["childProperty"]] = values[0]
                elif f["bind"] == "first":
                    filters[join["childProperty"]] = parent_rows[0][
                        join["parentProperty"]
                    ]
                else:
                    if len(values) > MAX_LIST_VALUES:
                        raise StitchingError(
                            "STITCHING_LIST_LIMIT",
                            f"{fid}: {len(values)} values exceed {MAX_LIST_VALUES}.",
                        )
                    filters[join["childProperty"]] = values
            select = sorted(set(f["select"]) | needed[fid])
            raw[fid] = list(fetch(f["entity"], select, filters, f["take"]))[: f["take"]]
    anchors = {a["entity"] for a in found["anchors"]}
    result = {
        fid: [{k: row[k] for k in fragments[fid]["select"] if k in row} for row in rows]
        for fid, rows in raw.items()
    }
    return {
        "concept": concept,
        "fragments": result,
        "anchored": any(
            rows for fid, rows in result.items() if fragments[fid]["entity"] in anchors
        ),
    }
