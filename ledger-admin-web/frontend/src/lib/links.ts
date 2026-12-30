// SPDX-License-Identifier: AGPL-3.0-or-later

export type Query = Record<string, string | number | boolean | string[] | null | undefined>;

/** An address with its parameters, the empty ones left out; a list is written as one parameter for each of its values. */
export function href(path: string, query: Query = {}): string {
  const parameters = new URLSearchParams();
  for (const [name, value] of Object.entries(query)) {
    for (const one of Array.isArray(value) ? value : [value]) {
      if (one !== null && one !== undefined && one !== "" && one !== false) parameters.append(name, String(one));
    }
  }
  const text = parameters.toString();
  return text ? `${path}?${text}` : path;
}

/** The page of a record, or null for a kind that has no page of its own. */
export function recordHref(entity: string, id: string): string | null {
  switch (entity.toLowerCase()) {
    case "issue":
      return `/issues/${encodeURIComponent(id)}`;
    case "spec":
      return href("/specs/detail", { id });
    case "task":
      return href("/tasks/detail", { id });
    case "adr":
      return `/adrs/${encodeURIComponent(id)}`;
    case "verification":
      return `/verifications/${encodeURIComponent(id)}`;
    case "test_case":
      return `/tests/${encodeURIComponent(id)}`;
    case "test_run":
      return `/tests/runs/${encodeURIComponent(id)}`;
    default:
      return null;
  }
}

/** Only http and https addresses become links; anything else stays text. */
export const isHttp = (address: string | null | undefined): address is string =>
  !!address && /^https?:\/\/[^\s]+$/i.test(address);
