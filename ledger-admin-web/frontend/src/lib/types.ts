// SPDX-License-Identifier: AGPL-3.0-or-later

export type Device = "phone" | "tablet" | "desktop";

export interface CodeName {
  group: string;
  code: string;
  nameKo: string;
  nameEn: string;
}

export interface SessionName {
  author: string;
  number: number;
  alias: string | null;
  historyAfterId: number;
  openedAt: string | null;
}

/** What the server tells every page beside its own properties (PageShell). */
export interface AppInfo {
  version: string;
  locale: string;
  device: Device;
  deviceChosen: boolean;
  console: boolean;
  signedIn: boolean;
  /** The signed-in one is the owner; a session that only may register a passkey is signed in without being it. */
  owner: boolean;
  oauthEnabled: boolean;
  /** This installation keeps attachments. */
  attachments: boolean;
  sourceUrl: string;
  csrf: string | null;
  reauthErrorKey: string | null;
  reauthSpent: boolean;
  codes: CodeName[];
  projects: Record<string, string>;
  sessions: SessionName[];
  /** The page may be kept, to be shown again before the server has answered for it. */
  keep?: boolean;
}

/** What a refused form adds to its page. */
export interface Refusal {
  formErrorDetail?: string | null;
  formErrorCode?: string | null;
  formOutdated?: boolean;
  /** Where what the refusal is about can be read. */
  formRefusalLink?: string;
  fieldErrors?: Record<string, string>;
  firstErrorField?: string;
}

/** What the page after a saved form says once. */
export interface Flash {
  flashKey?: string | null;
  flashArgs?: unknown[] | null;
  flashWarningKey?: string | null;
  flashWarningArgs?: unknown[] | null;
}

/** The properties that every page has. */
export interface BaseProps extends Refusal, Flash {
  app: AppInfo;
  errors: Record<string, string>;
  [name: string]: unknown;
}

export interface ProjectView {
  id: string;
  code: string;
  title: string;
  displayName: string;
  defaultProject: boolean;
  active: boolean;
}

export interface ProjectChoice {
  projects: ProjectView[];
  selected: string | null;
  selectedProject: ProjectView | null;
  hasInactiveProjects: boolean;
  /** False when the address names a project that is not in the list. */
  listed: boolean;
}

export interface Paging {
  number: number;
  limit: number;
  previousHref: string | null;
  nextHref: string | null;
}

/** The link that sorts a list by a date, and how the list is sorted by it now. */
export interface DateSort {
  href: string;
  ariaSort: string | null;
}

/** One page of a list. */
export interface ListPage<T> {
  items: T[];
  truncated: boolean;
  nextCursor: string | null;
  matchingCount: number | null;
}

/** The range of dates in the address of a list. */
export interface DateFilter {
  dateField: string | null;
  dateFrom: string | null;
  dateTo: string | null;
}

/** A common code with its names. */
export interface CodeValue extends CodeName {
  state: string;
}

export interface Limits {
  [name: string]: number;
}

export interface MilestoneName {
  milestoneId: string;
  name: string;
}
