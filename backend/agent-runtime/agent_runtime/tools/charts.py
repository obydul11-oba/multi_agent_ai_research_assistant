"""data_visualization (blueprint Ch.12.9, Ch.16.2): validates a declarative chart and fills in its data.

The model writes a small Vega-Lite specification; it never writes code and never supplies data. The platform accepts
a fixed subset of Vega-Lite v6 (``SUBSET_SCHEMA``, D88): one mark among bar, line, point and boxplot, x and y (and an
optional colour) bound to columns of the run's data file, with an optional aggregate. Anything else, remote data
URLs included, is rejected with the reasons. The returned spec is valid Vega-Lite with the data inlined: aggregates
are computed here, so the web app draws exactly the numbers this tool produced.
"""
import math
from typing import Any

import jsonschema
import pandas as pd

from agent_runtime.tools.stats import DataFile, frame, num

VEGA_LITE = "https://vega.github.io/schema/vega-lite/v6.json"
MARKS = ["bar", "line", "point", "boxplot"]
AGGREGATES = ["mean", "median", "sum", "count", "min", "max"]
MAX_POINTS = 5000
MAX_CATEGORIES = 50

_CHANNEL = {
    "type": "object",
    "additionalProperties": False,
    "properties": {
        "field": {"type": "string", "minLength": 1, "maxLength": 100},
        "type": {"enum": ["quantitative", "nominal", "ordinal"]},
        "aggregate": {"enum": AGGREGATES},
        "title": {"type": "string", "maxLength": 120},
    },
    "required": ["type"],
}

#: The accepted subset; every spec it admits is valid Vega-Lite.
SUBSET_SCHEMA: dict[str, Any] = {
    "$schema": "https://json-schema.org/draft/2020-12/schema",
    "type": "object",
    "additionalProperties": False,
    "properties": {
        "$schema": {"const": VEGA_LITE},
        "title": {"type": "string", "maxLength": 200},
        "description": {"type": "string", "maxLength": 500},
        "mark": {"oneOf": [
            {"enum": MARKS},
            {"type": "object", "additionalProperties": False, "required": ["type"],
             "properties": {"type": {"enum": MARKS}, "tooltip": {"type": "boolean"}}},
        ]},
        "encoding": {
            "type": "object",
            "additionalProperties": False,
            "properties": {"x": _CHANNEL, "y": _CHANNEL, "color": _CHANNEL},
            "required": ["x", "y"],
        },
        "width": {"type": "integer", "minimum": 50, "maximum": 1200},
        "height": {"type": "integer", "minimum": 50, "maximum": 1200},
    },
    "required": ["mark", "encoding"],
}
_VALIDATOR = jsonschema.Draft202012Validator(SUBSET_SCHEMA)


def _mark(spec: dict) -> str:
    m = spec["mark"]
    return m if isinstance(m, str) else m["type"]


def schema_errors(spec: dict) -> list[str]:
    errors = []
    if isinstance(spec, dict) and "data" in spec:
        errors.append("data must not be given: the platform fills it in from the data file (no URLs, no values)")
        spec = {k: v for k, v in spec.items() if k != "data"}
    for e in sorted(_VALIDATOR.iter_errors(spec), key=lambda e: list(e.absolute_path)):
        where = "/".join(str(p) for p in e.absolute_path) or "spec"
        errors.append(f"{where}: {e.message}"[:300])
    return errors


def build(spec: dict, data: DataFile | None) -> tuple[bool, dict, list[str]]:
    """``(valid, spec with inlined data, errors)``. Invalid specs come back unchanged, with every reason."""
    errors = schema_errors(spec)
    if errors:
        return False, spec, errors
    if data is None:
        return False, spec, ["data_file_id is required: charts are drawn from the run's data file"]
    df = frame(data)
    types = data.types()
    enc = spec["encoding"]
    for channel, e in enc.items():
        if e.get("aggregate") == "count":
            continue
        field = e.get("field")
        if field is None:
            errors.append(f"encoding/{channel}: field is required unless aggregate is count")
        elif field not in df.columns:
            errors.append(f"encoding/{channel}: unknown column {field!r}; the file has {list(df.columns)}")
        elif e["type"] == "quantitative" and types.get(field) not in ("INTEGER", "NUMBER", "BOOLEAN"):
            errors.append(f"encoding/{channel}: column {field!r} is not numeric, so it cannot be quantitative")
    mark = _mark(spec)
    aggregated = [c for c, e in enc.items() if "aggregate" in e]
    if len(aggregated) > 1:
        errors.append("only one channel may be aggregated")
    if mark == "boxplot" and aggregated:
        errors.append("a boxplot shows the distribution itself; remove the aggregate")
    if errors:
        return False, spec, errors

    if aggregated:
        values, enc, more = _aggregate(df, enc, aggregated[0])
    else:
        values, enc, more = _raw(df, enc)
    errors += more
    if errors:
        return False, spec, errors
    out = {"$schema": VEGA_LITE, **{k: v for k, v in spec.items() if k != "$schema"}, "encoding": enc,
           "data": {"values": values}}
    return True, out, []


def _raw(df: pd.DataFrame, enc: dict) -> tuple[list[dict], dict, list[str]]:
    fields = list(dict.fromkeys(e["field"] for e in enc.values()))
    rows = df[fields].dropna()
    if len(rows) > MAX_POINTS:
        return [], enc, [f"{len(rows)} rows are too many to draw one by one (at most {MAX_POINTS}); aggregate"]
    return [{f: _value(r[f]) for f in fields} for _, r in rows.iterrows()], enc, []


def _aggregate(df: pd.DataFrame, enc: dict, channel: str) -> tuple[list[dict], dict, list[str]]:
    agg = enc[channel]
    keys = [e["field"] for c, e in enc.items() if c != channel]
    if any(enc[c]["type"] == "quantitative" for c in enc if c != channel):
        return [], enc, ["with an aggregate, the other channels must be nominal or ordinal (the groups)"]
    groups = df.dropna(subset=keys).groupby(keys, sort=True)
    if groups.ngroups > MAX_CATEGORIES:
        return [], enc, [f"{groups.ngroups} groups are too many for one chart (at most {MAX_CATEGORIES})"]
    how = agg["aggregate"]
    name = f"{how}_{agg['field']}" if how != "count" else "count"
    if how == "count":
        series = groups.size()
    else:
        series = getattr(groups[agg["field"]], how)()
    values = []
    for key, v in series.items():
        key = key if isinstance(key, tuple) else (key,)
        values.append({**{k: _value(x) for k, x in zip(keys, key, strict=True)}, name: num(v)})
    title = agg.get("title") or (f"{how} of {agg['field']}" if how != "count" else "count")
    new = dict(enc)
    new[channel] = {"field": name, "type": "quantitative", "title": title}
    return values, new, []


def _value(x: Any) -> Any:
    if isinstance(x, str):
        return x
    if x is None or (isinstance(x, float) and math.isnan(x)) or x is pd.NA:
        return None
    return num(x)
