// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');

const SDK_VERSION = manifest.DEFAULT_TOOL_VERSION;

/** Symbol exported for compatibility with external metadata checks. */
const VERIDGER_CASE_META = Symbol.for('veridger.case.meta');

/** Non-mutating registry so frozen, sealed, or non-extensible callbacks never throw TypeError. */
const CASE_META_REGISTRY = new WeakMap();

const ALLOWED_META_KEYS = Object.freeze(new Set([
  'kind',
  'testRef',
  'title',
  'purpose',
  'preconditions',
  'steps',
  'expectedResult',
  'priority',
  'tags'
]));

function validateMetaKeys(keys, locationLabel) {
  const prefix = locationLabel ? `veridgerCase (${locationLabel})` : 'veridgerCase';
  for (const key of keys) {
    if (key === 'key') {
      throw new TypeError(`${prefix}: legacy v16 field 'key' is not supported in v17; rename to 'testRef'`);
    }
    if (key === 'name') {
      throw new TypeError(`${prefix}: legacy v16 field 'name' is not supported in v17; rename to 'title'`);
    }
    if (!ALLOWED_META_KEYS.has(key)) {
      throw new TypeError(`${prefix}: unknown metadata field '${key}'`);
    }
  }
}

function normalizeMeta(meta) {
  if (!meta || typeof meta !== 'object' || Array.isArray(meta)) {
    throw new TypeError('veridgerCase metadata must be a plain object');
  }
  validateMetaKeys(Object.keys(meta), null);
  const kind = meta.kind != null && String(meta.kind).trim().length > 0
    ? manifest.normalizeCaseKind(String(meta.kind))
    : null;
  const testRef = meta.testRef != null && String(meta.testRef).trim().length > 0
    ? manifest.normalizeTestRef(String(meta.testRef))
    : null;
  const title = meta.title != null && String(meta.title).trim().length > 0
    ? manifest.sanitizeQaSingleLine(String(meta.title), manifest.MAX_TITLE_CHARS)
    : null;
  const purpose = meta.purpose != null && String(meta.purpose).trim().length > 0
    ? manifest.sanitizeQaMultiLine(String(meta.purpose), manifest.MAX_PURPOSE_CHARS)
    : null;
  const preconditions = meta.preconditions != null && String(meta.preconditions).trim().length > 0
    ? manifest.sanitizeQaMultiLine(String(meta.preconditions), manifest.MAX_PRECONDITIONS_CHARS)
    : null;
  const steps = meta.steps != null && String(meta.steps).trim().length > 0
    ? manifest.sanitizeQaMultiLine(String(meta.steps), manifest.MAX_STEPS_CHARS)
    : null;
  const expectedResult = meta.expectedResult != null && String(meta.expectedResult).trim().length > 0
    ? manifest.sanitizeQaMultiLine(String(meta.expectedResult), manifest.MAX_EXPECTED_RESULT_CHARS)
    : null;
  const priority = meta.priority != null && String(meta.priority).trim().length > 0
    ? manifest.normalizePriority(String(meta.priority))
    : null;
  const rawTags = meta.tags == null ? [] : (Array.isArray(meta.tags) ? meta.tags : [meta.tags]);
  const tags = Object.freeze(manifest.normalizeTags(rawTags));
  return Object.freeze({
    kind,
    testRef,
    title,
    purpose,
    preconditions,
    steps,
    expectedResult,
    priority,
    tags
  });
}

/**
 * Attaches Veridger v17 QA test case metadata (case kind, stable testRef, title, purpose, preconditions, steps,
 * expectedResult, priority, tags) to a Jest, Vitest, or node:test callback with zero runtime network calls and
 * zero external dependencies.
 *
 * Recognized identically by the JS/TS discovery scripts, reporters, and `ledger-cli tests-scan`.
 *
 * Example:
 *   test('rejects expired token', veridgerCase({
 *     kind: 'SEC',
 *     testRef: 'auth.expired',
 *     title: 'Reject expired token (PRJ-S-0001)',
 *     purpose: 'Ensure expired tokens return HTTP 401',
 *     priority: 'P1',
 *     tags: ['security']
 *   }, () => { ... }));
 */
function veridgerCase(meta, fn) {
  const normalized = normalizeMeta(meta);
  if (typeof fn !== 'function') {
    throw new TypeError('veridgerCase requires a test callback function as its second argument');
  }
  CASE_META_REGISTRY.set(fn, normalized);
  return fn;
}

/** Returns the frozen Veridger case metadata attached to `fn`, or null when absent. */
function getVeridgerCaseMeta(fn) {
  if (typeof fn !== 'function') {
    return null;
  }
  const registered = CASE_META_REGISTRY.get(fn);
  if (registered) {
    return registered;
  }
  const meta = fn[VERIDGER_CASE_META];
  return meta && typeof meta === 'object' ? meta : null;
}

module.exports = {
  SDK_VERSION,
  ALLOWED_META_KEYS,
  validateMetaKeys,
  VERIDGER_CASE_META,
  veridgerCase,
  getVeridgerCaseMeta
};
