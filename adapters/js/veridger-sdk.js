// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');

// Each export has the type that veridger-sdk.d.ts declares for it, so an editor checks the two against each other.

/** @type {typeof import('./veridger-sdk').SDK_VERSION} */
const SDK_VERSION = manifest.DEFAULT_TOOL_VERSION;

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

/** @type {typeof import('./veridger-sdk').validateMetaKeys} */
function validateMetaKeys(keys, locationLabel) {
  const prefix = locationLabel ? `veridgerCase (${locationLabel})` : 'veridgerCase';
  for (const key of keys) {
    if (key === 'key') {
      throw new TypeError(`${prefix}: the old field 'key' is no longer read; rename it to 'testRef'`);
    }
    if (key === 'name') {
      throw new TypeError(`${prefix}: the old field 'name' is no longer read; rename it to 'title'`);
    }
    if (!ALLOWED_META_KEYS.has(key)) {
      throw new TypeError(`${prefix}: unknown metadata field '${key}'`);
    }
  }
}

/**
 * A plain object: a key it inherits from another prototype would be read without ever being checked.
 * @type {typeof import('./veridger-sdk').requirePlainObject}
 */
function requirePlainObject(meta, label) {
  const proto = meta && typeof meta === 'object' && !Array.isArray(meta) ? Object.getPrototypeOf(meta) : undefined;
  if (proto !== Object.prototype && proto !== null) {
    throw new TypeError(`${label} must be a plain object`);
  }
}

/**
 * The checked and normalized form of the metadata of a case, the one rule of `veridgerCase`, of the `veridger` object in the
 * meta of a Vitest test (`locationLabel` names it in an error) and of the discovery that reads `veridgerCase` from the source.
 */
function normalizeMeta(meta, locationLabel) {
  requirePlainObject(meta, locationLabel || 'veridgerCase metadata');
  validateMetaKeys(Object.keys(meta), locationLabel);
  const declaredKind = manifest.strictText(meta.kind, 'case_kind');
  const kind = declaredKind === null ? null : manifest.normalizeCaseKind(declaredKind);
  const declaredRef = manifest.strictText(meta.testRef, 'test_ref');
  const testRef = declaredRef === null ? null : manifest.normalizeTestRef(declaredRef);
  const title = manifest.sanitizeQaSingleLine(meta.title, manifest.MAX_TITLE_CHARS);
  const purpose = manifest.sanitizeQaMultiLine(meta.purpose, manifest.MAX_PURPOSE_CHARS);
  const preconditions = manifest.sanitizeQaMultiLine(meta.preconditions, manifest.MAX_PRECONDITIONS_CHARS);
  const steps = manifest.sanitizeQaMultiLine(meta.steps, manifest.MAX_STEPS_CHARS);
  const expectedResult = manifest.sanitizeQaMultiLine(meta.expectedResult, manifest.MAX_EXPECTED_RESULT_CHARS);
  const priority = manifest.normalizePriority(meta.priority);
  const tags = Object.freeze(manifest.normalizeTags(manifest.declaredTags(meta.tags)));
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
 * Attaches Veridger QA test case metadata (case kind, stable testRef, title, purpose, preconditions, steps,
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
  const normalized = normalizeMeta(meta, null);
  if (typeof fn !== 'function') {
    throw new TypeError('veridgerCase requires a test callback function as its second argument');
  }
  CASE_META_REGISTRY.set(fn, normalized);
  return fn;
}

/**
 * Returns the frozen Veridger case metadata attached to `fn`, or null when absent.
 * @param {unknown} fn
 * @returns {import('./veridger-sdk').NormalizedVeridgerCaseMeta | null}
 */
function getVeridgerCaseMeta(fn) {
  if (typeof fn !== 'function') {
    return null;
  }
  return CASE_META_REGISTRY.get(fn) || null;
}

module.exports = {
  SDK_VERSION,
  ALLOWED_META_KEYS,
  validateMetaKeys,
  requirePlainObject,
  normalizeMeta,
  veridgerCase,
  getVeridgerCaseMeta
};
