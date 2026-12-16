// SPDX-License-Identifier: AGPL-3.0-or-later

export declare const SDK_VERSION: string;
export declare const VERIDGER_CASE_META: unique symbol;

export type VeridgerCasePriority = 'P1' | 'P2' | 'P3';

export interface VeridgerCaseMeta {
  /** Optional uppercase test case kind code (`^[A-Z][A-Z0-9_]{0,31}$`, defaults to `'UNIT'`). */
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
  /** Optional normalized tags attached to this test case (no commas or ledger IDs). */
  readonly tags?: readonly string[];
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

export declare function veridgerCase<F extends (...args: any[]) => any>(meta: VeridgerCaseMeta, fn: F): F;

export declare function getVeridgerCaseMeta(fn: unknown): NormalizedVeridgerCaseMeta | null;
