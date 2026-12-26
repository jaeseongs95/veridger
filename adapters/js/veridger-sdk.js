// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');

// Each export has the type that veridger-sdk.d.ts declares for it, so an editor checks the two against each other.

/** @type {typeof import('./veridger-sdk').SDK_VERSION} */
const SDK_VERSION = manifest.DEFAULT_TOOL_VERSION;

/**
 * Declares the kind of all tests of a file: called once, at the top of the file, with the code of a test case kind.
 *
 *   veridgerKind('UNIT');
 *
 * The static discovery and the reporters read the call in the source, so the kind must be written there as a text.
 * @type {typeof import('./veridger-sdk').veridgerKind}
 */
function veridgerKind(kind) {
  manifest.checkKind(kind);
}

/**
 * Links a test to the test cases it checks, by the numbers that the server issued for them.
 *
 *   test('adds item', veridgerCase('SHOP-TC-UNIT-0001', () => { ... }));
 *   test('refuses a guest', veridgerCase(['SHOP-TC-UNIT-0002', 'SHOP-TC-UNIT-0007'], () => { ... }));
 *
 * It belongs on a test and not on a describe. It gives the callback back as it is: the static discovery and the reporters read
 * the numbers in the source, so they must be written there as texts.
 * @type {typeof import('./veridger-sdk').veridgerCase}
 */
function veridgerCase(caseIds, fn) {
  manifest.checkCaseIds(caseIds);
  if (typeof fn !== 'function') {
    throw new TypeError('veridgerCase requires a test callback function as its second argument');
  }
  return fn;
}

module.exports = {
  SDK_VERSION,
  veridgerKind,
  veridgerCase
};
// a statement of its own: Node.js finds the names for an `import` only in an object that is written after `module.exports =`
Object.freeze(module.exports);
