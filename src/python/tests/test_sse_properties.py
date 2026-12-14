"""Property-based (fuzz) tests for the SSE parser, which reads untrusted network input.

Hypothesis generates streams from the characters that matter to SSE (line endings, field names, NUL, the
Unicode line separators the parser must not treat as line ends, BOM, multi-byte characters) and checks
properties that must hold for every input and every way of cutting it into chunks.
"""

from __future__ import annotations

import itertools
from typing import TypeVar

from hypothesis import given, settings
from hypothesis import strategies as st

from foundgine import SseEvent, SseParser

_PIECES = st.one_of(
    st.sampled_from(list("dataidenvrty:\r\n \x00\x0b\x0c\x1c\x85\u2028\u2029\ufeff0123\u00e9\U0001f600")),
    st.sampled_from(["data: ", "id: ", "event: ", "retry: ", "\r\n", "\n\n", "\r\r", ": comment"]),
    st.text(max_size=6),
)
_STREAMS = st.lists(_PIECES, max_size=60).map("".join)
_CUTS = st.lists(st.integers(min_value=0, max_value=400), max_size=8)

_FUZZ = settings(max_examples=300, deadline=None)

T = TypeVar("T", str, bytes)


def _cut(data: T, points: list[int]) -> list[T]:
    bounds = [0, *sorted({min(p, len(data)) for p in points}), len(data)]
    return [data[a:b] for a, b in itertools.pairwise(bounds)]


def _run(chunks: list[str] | list[bytes]) -> tuple[list[SseEvent], SseParser]:
    parser = SseParser()
    events: list[SseEvent] = []
    for chunk in chunks:
        events += parser.push(chunk)
    return events, parser


@_FUZZ
@given(text=st.text(max_size=300))
def test_arbitrary_text_never_raises(text: str) -> None:
    _run([text])


@_FUZZ
@given(text=_STREAMS, points=_CUTS)
def test_events_do_not_depend_on_how_text_is_chunked(text: str, points: list[int]) -> None:
    whole, whole_parser = _run([text])
    parts, parts_parser = _run(_cut(text, points))
    chars, _ = _run(list(text))
    assert whole == parts == chars
    assert whole_parser.last_event_id == parts_parser.last_event_id
    assert whole_parser.retry_ms == parts_parser.retry_ms


@_FUZZ
@given(text=_STREAMS, points=_CUTS)
def test_events_do_not_depend_on_how_utf8_bytes_are_chunked(text: str, points: list[int]) -> None:
    data = text.encode("utf-8")
    whole, _ = _run([data])
    parts, _ = _run(_cut(data, points))
    assert whole == parts


@_FUZZ
@given(text=_STREAMS)
def test_parser_state_invariants(text: str) -> None:
    events, parser = _run([text])
    assert parser.retry_ms is None or parser.retry_ms >= 0
    assert parser.last_event_id is None or "\x00" not in parser.last_event_id
    assert all(event.id is None or "\x00" not in event.id for event in events)
