// SPDX-License-Identifier: AGPL-3.0-or-later
import type { LastResult } from "./types";

export interface Row {
  kind: string;
  id: string;
  title: string;
  standing: string;
  regression: boolean | null;
  waiverReason: string | null;
  cases: number;
  casesLeftOut: number;
  droppedItems: number;
  itemsWithoutCase: number;
  recheck: number;
  returnedResults: number;
}

export interface OfKind {
  kind: string;
  rows: Row[];
  counts: Record<string, number>;
  leftOut: number;
  returnedResults: number;
}

export interface Entry {
  record: string;
  entity: string;
  caseId: string | null;
  text: string;
  state: string;
  last: LastResult | null;
}

/** The standings from the one that needs work most. */
export const STANDINGS = ["FAILED", "NO_CASE", "NOT_RUN", "PARTIAL", "WAIVED", "CONFIRMED", "CONFIRMED_UNSPLIT"];
