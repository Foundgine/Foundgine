// Property-based fuzz tests (fast-check) for the SSE parser, the one component that consumes untrusted network bytes.
// Deterministic by default; set FUZZ_RUNS to run longer and FUZZ_SEED to replay a failure.
import test from 'node:test';
import assert from 'node:assert/strict';
import fc from 'fast-check';
import { SseParser } from '../dist/index.js';

const runs = Number(process.env.FUZZ_RUNS ?? 500);
const seed = process.env.FUZZ_SEED === undefined ? 20261207 : Number(process.env.FUZZ_SEED);
const cfg = { numRuns: runs, seed };

// Text biased toward SSE syntax so that the interesting branches are reached.
const piece = fc.oneof(
  fc.constantFrom('data', 'id', 'event', 'retry', ':', ': ', '\n', '\r', '\r\n', '\n\n', '\0', '\uFEFF', '\u2028', '\u0085', '€'),
  fc.string({ unit: 'binary' }),
);
const sseText = fc.array(piece, { maxLength: 40 }).map((a) => a.join(''));

function feedAll(chunks) {
  const p = new SseParser();
  const events = [];
  for (const c of chunks) events.push(...p.push(c));
  return { events, parser: p };
}

// Cut a string at arbitrary points.
const split = (s, cuts) => {
  const points = [...new Set(cuts.map((c) => c % (s.length + 1)))].sort((a, b) => a - b);
  const out = [];
  let prev = 0;
  for (const pt of points) { out.push(s.slice(prev, pt)); prev = pt; }
  out.push(s.slice(prev));
  return out;
};

test('fuzz: string input never throws and yields well-formed events', () => {
  fc.assert(fc.property(sseText, (text) => {
    const { events, parser } = feedAll([text]);
    for (const e of events) {
      assert.equal(typeof e.data, 'string');
      assert.ok(e.id === undefined || (typeof e.id === 'string' && !e.id.includes('\0')));
      assert.ok(e.event === undefined || typeof e.event === 'string');
    }
    assert.ok(parser.retryMs === undefined || (Number.isInteger(parser.retryMs) && parser.retryMs >= 0));
  }), cfg);
});

test('fuzz: result does not depend on how the stream is chunked', () => {
  fc.assert(fc.property(sseText, fc.array(fc.nat(), { maxLength: 12 }), (text, cuts) => {
    const whole = feedAll([text]);
    const parts = feedAll(split(text, cuts));
    assert.deepEqual(parts.events, whole.events);
    assert.equal(parts.parser.lastEventId, whole.parser.lastEventId);
    assert.equal(parts.parser.retryMs, whole.parser.retryMs);
  }), cfg);
});

test('fuzz: valid UTF-8 split at arbitrary byte boundaries decodes like the whole string', () => {
  fc.assert(fc.property(sseText.filter((t) => !t.includes('\uFFFD') && !/[\uD800-\uDFFF]/.test(t)), fc.array(fc.nat(), { maxLength: 12 }), (text, cuts) => {
    const bytes = new TextEncoder().encode(text);
    const points = [...new Set(cuts.map((c) => c % (bytes.length + 1)))].sort((a, b) => a - b);
    const chunks = [];
    let prev = 0;
    for (const pt of points) { chunks.push(bytes.slice(prev, pt)); prev = pt; }
    chunks.push(bytes.slice(prev));
    assert.deepEqual(feedAll(chunks).events, feedAll([text]).events);
  }), cfg);
});

test('fuzz: arbitrary bytes either parse or fail with a decode error, never anything else', () => {
  fc.assert(fc.property(fc.uint8Array({ maxLength: 256 }), (bytes) => {
    try {
      feedAll([bytes]);
    } catch (e) {
      assert.ok(e instanceof TypeError, `unexpected ${e}`);
    }
  }), cfg);
});

test('fuzz: a block ending in a blank line dispatches exactly its data lines', () => {
  fc.assert(fc.property(fc.array(fc.string({ unit: 'grapheme-ascii' }).filter((s) => !/[\r\n]/.test(s)), { minLength: 1, maxLength: 8 }), (lines) => {
    const { events } = feedAll([lines.map((l) => `data:${l}\n`).join('') + '\n']);
    assert.equal(events.length, 1);
    assert.equal(events[0].data, lines.map((l) => (l.startsWith(' ') ? l.slice(1) : l)).join('\n'));
  }), cfg);
});

// Independent reference model of the WHATWG event-stream algorithm: normalise line endings, split, interpret.
function reference(text) {
  if (text.startsWith('\uFEFF')) text = text.slice(1);
  const lines = text.replace(/\r\n|\r/g, '\n').split('\n');
  lines.pop(); // the last element is an unterminated line, which is not processed
  const events = [];
  let data = [], id, ev, lastEventId, retryMs;
  for (const line of lines) {
    if (line === '') {
      if (id !== undefined) lastEventId = id;
      if (data.length > 0) events.push({ ...(id === undefined ? {} : { id }), ...(ev === undefined ? {} : { event: ev }), data: data.join('\n') });
      data = []; id = undefined; ev = undefined;
      continue;
    }
    if (line.startsWith(':')) continue;
    const c = line.indexOf(':');
    const name = c < 0 ? line : line.slice(0, c);
    let value = c < 0 ? '' : line.slice(c + 1);
    if (value.startsWith(' ')) value = value.slice(1);
    if (name === 'data') data.push(value);
    else if (name === 'id') { if (!value.includes('\0')) id = value; }
    else if (name === 'event') ev = value;
    else if (name === 'retry' && /^[0-9]+$/.test(value)) retryMs = Number(value);
  }
  return { events, lastEventId, retryMs };
}

test('fuzz: parser agrees with an independent reference model of the spec', () => {
  fc.assert(fc.property(sseText, fc.array(fc.nat(), { maxLength: 12 }), (text, cuts) => {
    const expected = reference(text);
    const actual = feedAll(split(text, cuts));
    assert.deepEqual(actual.events, expected.events);
    assert.equal(actual.parser.lastEventId, expected.lastEventId);
    assert.equal(actual.parser.retryMs, expected.retryMs);
  }), cfg);
});
