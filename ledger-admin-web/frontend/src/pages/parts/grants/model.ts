// SPDX-License-Identifier: AGPL-3.0-or-later
// The data of the access page.
import { t } from "@/lib/i18n";
import { shortId } from "@/lib/labels";
import type { Flash, Paging, ProjectChoice, ProjectView, Refusal } from "@/lib/types";

export interface ProjectGrant {
  project: string;
  scopes: string[];
  expiresAt: string | null;
  mixedExpiry: boolean;
  note: string | null;
  grantIds: string;
  expiresAtIso: string;
  scopeCount: number;
  read: boolean;
  verify: boolean;
}

export interface SessionCard {
  author: string;
  projects: ProjectGrant[];
  availableProjects: string[];
  totalGrantCount: number;
  projectCount: number;
  host: string;
}

export interface SessionRow {
  author: string;
  alias: string | null;
  earliestExpiry: string | null;
  card: SessionCard;
  selected: boolean;
  href: string;
  label: string;
}

export interface SessionDetail {
  session: { author: string; number: number; alias: string | null };
  lastUsedAt: string | null;
  earliestExpiry: string | null;
  card: SessionCard;
  label: string;
  shownAlias: string;
}

/** A set of permissions that the product offers. */
export interface ProvidedPreset {
  name: string;
  scopes: string[];
}

export interface GrantPreset {
  id: string;
  name: string;
  description: string | null;
  scopes: string[];
  defaultExpiryDays: number | null;
  version: number;
  hasSensitiveScopes: boolean;
}

export interface GrantsProps extends Refusal, Flash {
  filter: {
    q: string | null;
    host: string[] | null;
    project: string | null;
    scope: string[] | null;
    statusValue: string;
    sortValue: string;
  };
  paging: Paging;
  returnTo: string;
  listHref: string;
  resetHref: string;
  sessionTotal: number;
  grantedCount: number;
  noneCount: number;
  grantedHref: string;
  noneHref: string;
  matchingCount: number;
  rows: SessionRow[];
  selectionRequested: boolean;
  sessionDetail: SessionDetail | null;
  knownHosts: string[];
  filterHosts: string[];
  projectNames: Record<string, string>;
  choice: ProjectChoice;
  filterProjects: ProjectView[];
  scopes: string[];
  providedPresets: ProvidedPreset[];
  presets: GrantPreset[];
  statuses: string[];
  sorts: string[];
  sizes: number[];
  noAliasShown: string;
}

export const SENSITIVE = new Set(["verify", "rule_publish", "rule_propose"]);

/** The group of a permission is what its token starts with; reading and judging stand alone. */
export const groupOf = (token: string) => (token.includes("_") ? token.slice(0, token.indexOf("_")) : null);

export const groupsOf = (tokens: string[]): string[] => [...new Set(tokens.map(groupOf).filter((group) => group !== null))];

export const sameScopes = (a: string[], b: string[]) => a.length === b.length && a.every((token) => b.includes(token));

export const daysFromNow = (days: number) => new Date(Date.now() + days * 86_400_000).toISOString().replace(/\.\d{3}Z$/, "Z");

/** A session without a name: the kind of client and the start of a generated id; a typed id stays whole. */
export function sessionLabel(label: string, author: string): string {
  if (label !== author) return label;
  const at = author.indexOf(":");
  const id = author.slice(at + 1);
  return at > 0 && shortId(id) !== id ? `${hostName(author.slice(0, at))} ${shortId(id)}` : author;
}

/** The name of a kind of client, from the list in the bundle ("claude: Claude Code; codex: Codex"). */
export function hostName(host: string): string {
  const entry = t("grants.hostNames")
    .split(";")
    .map((one) => one.split(":"))
    .find(([token]) => token?.trim() === host.trim().toLowerCase());
  return entry?.[1]?.trim() ?? host;
}
