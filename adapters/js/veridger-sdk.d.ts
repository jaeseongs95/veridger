// SPDX-License-Identifier: AGPL-3.0-or-later

export declare const SDK_VERSION: string;

export type VeridgerCasePriority = 'P1' | 'P2' | 'P3';

export interface VeridgerCaseMeta {
  /** Optional uppercase test case kind code (`^[A-Z][A-Z0-9_]{0,31}$`); without it, `veridger-test-kinds.txt` gives the kind. */
  readonly kind?: string;
  /** Optional stable runner reference overriding the derived test name (<= 512 UTF-8 bytes; must not contain ledger IDs). */
  readonly testRef?: string;
  /** Optional single-line QA title (1..300 chars; preserves ledger IDs for requirement traceability). */
  readonly title?: string;
  /** Optional multi-line QA purpose (1..2000 chars; preserves ledger IDs; falls back to JSDoc or title). */
  readonly purpose?: string;
  /** Optional multi-line QA preconditions (<= 2000 chars; preserves ledger IDs). */
  readonly preconditions?: string;
  /** Optional multi-line QA execution steps (<= 4000 chars; preserves ledger IDs). */
  readonly steps?: string;
  /** Optional multi-line QA expected result (<= 2000 chars; preserves ledger IDs). */
  readonly expectedResult?: string;
  /** Optional QA priority (`'P1' | 'P2' | 'P3'`). */
  readonly priority?: VeridgerCasePriority;
  /** Optional tags of this test case (no commas or ledger IDs); one tag may be given as a plain string. */
  readonly tags?: string | readonly string[];
}

export interface NormalizedVeridgerCaseMeta {
  readonly kind: string | null;
  readonly testRef: string | null;
  readonly title: string | null;
  readonly purpose: string | null;
  readonly preconditions: string | null;
  readonly steps: string | null;
  readonly expectedResult: string | null;
  readonly priority: VeridgerCasePriority | null;
  readonly tags: readonly string[];
}

/** The fields `veridgerCase` reads; any other field is refused. */
export declare const ALLOWED_META_KEYS: ReadonlySet<keyof VeridgerCaseMeta>;

/** Throws a `TypeError` naming the first of `keys` that is not one of {@link ALLOWED_META_KEYS}. */
export declare function validateMetaKeys(keys: Iterable<string>, locationLabel: string | null): void;

/** Throws a `TypeError` unless `meta` is a plain object (its prototype `Object.prototype` or `null`). */
export declare function requirePlainObject(meta: unknown, label: string): void;

/** The checked and normalized metadata, by the rules of `veridgerCase`; `locationLabel` names the object in an error. */
export declare function normalizeMeta(meta: unknown, locationLabel: string | null): NormalizedVeridgerCaseMeta;

export declare function veridgerCase<F extends (...args: any[]) => any>(meta: VeridgerCaseMeta, fn: F): F;

export declare function getVeridgerCaseMeta(fn: unknown): NormalizedVeridgerCaseMeta | null;
