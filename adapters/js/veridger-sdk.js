// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');

/** Symbol exported for compatibility with external metadata checks. */
const VERIDGER_CASE_META = Symbol.for('veridger.case.meta');

/** Non-mutating registry so frozen, sealed, or non-extensible callbacks never throw TypeError. */
const CASE_META_REGISTRY = new WeakMap();

function normalizeMeta(meta) {
  if (!meta || typeof meta !== 'object' || Array.isArray(meta)) {
    throw new TypeError('veridgerCase metadata must be a plain object');
  }
  const key = meta.key != null && String(meta.key).trim().length > 0
    ? manifest.normalizeKey(String(meta.key))
    : null;
  const name = meta.name != null && String(meta.name).trim().length > 0
    ? String(meta.name).trim()
    : null;
  const rawTags = meta.tags == null ? [] : (Array.isArray(meta.tags) ? meta.tags : [meta.tags]);
  const tags = Object.freeze(manifest.normalizeTags(rawTags));
  return Object.freeze({ key, name, tags });
}

/**
 * Attaches Veridger test case metadata (stable key, display name, tags) to a Jest, Vitest, or node:test
 * test callback with zero runtime network calls and zero external dependencies.
 *
 * Recognized identically by the JS/TS discovery scripts, reporters, and `ledger-cli tests-scan`.
 *
 * Example:
 *   test('rejects expired token', veridgerCase({ key: 'auth.expired', tags: ['security'] }, () => { ... }));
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
  VERIDGER_CASE_META,
  veridgerCase,
  getVeridgerCaseMeta
};
