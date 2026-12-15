// SPDX-License-Identifier: AGPL-3.0-or-later

export declare const VERIDGER_CASE_META: unique symbol;

export interface VeridgerCaseMeta {
  /** Optional stable key overriding the derived test name (<= 512 UTF-8 bytes; must not contain ledger IDs). */
  readonly key?: string;
  /** Optional human-readable display name recorded in the Veridger test manifest. */
  readonly name?: string;
  /** Optional normalized tags attached to this test case. */
  readonly tags?: readonly string[];
}

export interface NormalizedVeridgerCaseMeta {
  readonly key: string | null;
  readonly name: string | null;
  readonly tags: readonly string[];
}

export declare function veridgerCase<F extends (...args: any[]) => any>(meta: VeridgerCaseMeta, fn: F): F;

export declare function getVeridgerCaseMeta(fn: unknown): NormalizedVeridgerCaseMeta | null;
