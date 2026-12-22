// SPDX-License-Identifier: AGPL-3.0-or-later

export declare const SDK_VERSION: string;

/**
 * Declares the kind of all tests of a file. Call it once, at the top of the file, with the code of a test case kind
 * (`^[A-Z][A-Z0-9_]{0,31}$`) written as a text: `veridgerKind('UNIT')`.
 */
export declare function veridgerKind(kind: string): void;

/**
 * Links a test to the test cases it checks: `test('adds item', veridgerCase('SHOP-TC-UNIT-0001', () => { ... }))`. The numbers
 * are the ones that the server issued, written as texts, and their kind is the kind of the file. Returns `fn` as it is.
 */
export declare function veridgerCase<F extends (...args: any[]) => any>(caseIds: string | readonly string[], fn: F): F;
