// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');

/** Symbol under which Veridger test case metadata is attached to test functions. */
const VERIDGER_CASE_META = Symbol.for('veridger.case.meta');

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
  let target = fn;
  if (Object.isFrozen(fn)) {
    target = function veridgerWrappedTest(...args) {
      return fn.apply(this, args);
    };
  }
  Object.defineProperty(target, VERIDGER_CASE_META, {
    value: normalized,
    enumerable: false,
    configurable: true,
    writable: false
  });
  return target;
}

/** Returns the frozen Veridger case metadata attached to `fn`, or null when absent. */
function getVeridgerCaseMeta(fn) {
  if (typeof fn !== 'function') {
    return null;
  }
  const meta = fn[VERIDGER_CASE_META];
  return meta && typeof meta === 'object' ? meta : null;
}

module.exports = {
  VERIDGER_CASE_META,
  veridgerCase,
  getVeridgerCaseMeta
};
