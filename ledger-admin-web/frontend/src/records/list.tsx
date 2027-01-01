// SPDX-License-Identifier: AGPL-3.0-or-later
// What the lists of records have in common: their filters, their columns and the page without a project.
import { ArrowUpDown, Flag } from "lucide-react";
import type { ReactNode } from "react";
import { type Column, type Filter, useKit } from "@/devices/kit";
import { useApp, useProps } from "@/lib/app";
import { sortAsAsked, useAsked } from "@/lib/asked";
import { t } from "@/lib/i18n";
import { type LabelKind, label, localName } from "@/lib/labels";
import type { CodeValue, DateFilter, DateSort, ListPage, Paging, ProjectChoice } from "@/lib/types";
import { Button, ButtonLink } from "@/ui/button";
import type { Option } from "@/ui/field";
import { Empty } from "@/ui/layout";
import { Menu } from "@/ui/menu";
import { Code, None, Time } from "@/ui/text";
import { anyOption, chosenOf } from "./filters";

/** The properties that every list of records has. */
export interface ListProps<T, F> {
  choice: ProjectChoice;
  filter: F;
  page: ListPage<T>;
  paging: Paging;
  sizes: number[];
  hasFilters: boolean;
  resetHref: string;
}

export interface DatedList {
  dates: DateFilter;
  createdSort: DateSort;
  updatedSort: DateSort;
}

export interface MilestoneOptions {
  milestoneOptions: string[];
  milestoneListed: boolean;
}

/** The options of a filter: every value of a closed set, after "any". */
export const valueOptions = (kind: LabelKind, values: string[]): Option[] => [
  anyOption(),
  ...values.map((value) => ({ value, label: label(kind, value) })),
];

export const codeOptions = (codes: CodeValue[]): Option[] => [
  anyOption(),
  ...codes.map((code) => ({ value: code.code, label: localName(code.nameKo, code.nameEn, code.code) })),
];

export function milestoneFilter({ milestoneOptions, milestoneListed }: MilestoneOptions, value: string | null): Filter {
  const options = [anyOption(), ...milestoneOptions.map((name) => ({ value: name, label: name }))];
  // the address may name a milestone that the project does not have; it stays visible, because it narrows the list
  if (value && !milestoneListed) options.push({ value, label: value });
  return { type: "select", name: "milestone", label: t("milestones.column"), value, options };
}

/**
 * The owner to narrow to, chosen by name among the sessions that the console knows: nobody knows the id of a session by heart.
 * The sessions come with every page, so the list costs no reading of the records.
 */
export function useOwnerFilter(value: string[] | null, name: (id: string) => string): Filter {
  const authors = [...new Set(useApp().sessions.map((session) => session.author))];
  return {
    more: true,
    type: "select",
    multiple: true,
    name: "owner",
    label: t("common.owner"),
    value,
    options: choicesOf(authors, value, name),
  };
}

/** The options of a filter over the values that the records have. The address may name another one; it stays visible. */
export function choicesOf(values: string[], value: string | string[] | null, name: (value: string) => string = (one) => one): Option[] {
  const all = [...values, ...chosenOf(value).filter((one) => !values.includes(one))];
  return [anyOption(), ...all.map((one) => ({ value: one, label: name(one) }))];
}

export const datesFilter = (dates: DateFilter, single?: boolean): Filter => ({
  type: "dates",
  name: "dates",
  label: t("dates.range"),
  field: dates.dateField,
  from: dates.dateFrom,
  to: dates.dateTo,
  single,
});

export const idColumn = <T extends { id: string }>(): Column<T> => ({
  key: "id",
  header: t("col.id"),
  cell: (row) => <Code className="text-muted">{row.id}</Code>,
});

/** The latest of the milestones and how many more there are; the server gives the latest first. */
export const latestMilestone = ([latest, ...others]: string[]): string =>
  [latest, others.length > 0 && t("tests.cases.milestonesMore", others.length)].filter(Boolean).join(" ");

export const milestoneColumn = <T extends { milestones: string[] }>(): Column<T> => ({
  key: "milestones",
  header: t("milestones.column"),
  cell: (row) =>
    row.milestones.length ? (
      <span className="block w-max max-w-36 whitespace-normal break-words @max-3xl:max-w-28 @7xl:max-w-72">
        {latestMilestone(row.milestones)}
      </span>
    ) : (
      <None />
    ),
});

// the column that the list is sorted by stays on a narrow list, or nobody could tell what the order is
export const updatedColumn = <T extends { updatedAt: string }>(sort?: DateSort): Column<T> => ({
  key: "updated",
  header: t("col.updated"),
  sort,
  wideOnly: !sort?.ariaSort,
  wrap: true,
  cell: (row) => <Time at={row.updatedAt} className="text-muted" />,
});

export const createdColumn = <T extends { createdAt: string }>(sort?: DateSort): Column<T> => ({
  key: "created",
  header: t("col.created"),
  sort,
  desktopOnly: !sort?.ariaSort,
  wrap: true,
  cell: (row) => <Time at={row.createdAt} className="text-muted" />,
});

/**
 * The newest milestone in the line of facts of a phone row; its sign says what the version is of. A very long name is cut at one
 * line, so that one row does not stand several lines higher than the others; how many more there are is never cut, and the
 * record shows every name.
 */
export const MilestoneFact = ({ names: [latest, ...others] }: { names: string[] }) => (
  <span className="flex max-w-full items-center gap-1">
    <Flag aria-hidden="true" className="size-3.5 shrink-0" />
    <span className="sr-only">{t("milestones.column")} </span>
    <span className="min-w-0 truncate">{latest}</span>
    {others.length > 0 && <span className="shrink-0">{t("tests.cases.milestonesMore", others.length)}</span>}
  </span>
);

/** A time in the line of facts of a phone, with the word that tells which time it is. */
export const TimeFact = ({ name, at }: { name: string; at: string }) => (
  <>
    {name} <Time at={at} />
  </>
);

/**
 * The order of a list on a phone, which has no column headers to press. Every item says the order it gives: the link of the date
 * that sorts the list now turns it around, the link of another one starts with the newest.
 */
export function SortMenu({ sorts }: { sorts: { name: string; sort: DateSort | undefined }[] }) {
  const { device } = useKit();
  useAsked();
  const known = sorts.filter((one): one is { name: string; sort: DateSort } => !!one.sort);
  if (device !== "phone" || known.length === 0) return null;
  const now = known.find((one) => one.sort.ariaSort);
  const told = now ? t(now.sort.ariaSort === "ascending" ? "sort.now.oldest" : "sort.now.newest", now.name) : t("sort.label");
  return (
    <Menu
      label={told}
      // the order of the list is read on its button, not only heard
      trigger={
        <Button icon={<ArrowUpDown />} aria-label={told}>
          <span className="max-w-48">{told}</span>
        </Button>
      }
      actions={known.map(({ name, sort }) => ({
        label: t(sort.ariaSort === "descending" ? "sort.oldest" : "sort.newest", name),
        href: sortAsAsked(sort.href),
        keep: true,
      }))}
    />
  );
}

/** Why a list has no rows: nothing was recorded yet, or the filters let nothing through. */
export const EmptyList = ({ filtered, resetHref }: { filtered: boolean; resetHref: string }) =>
  filtered ? (
    <Empty title={t("common.noMatch")} action={<ButtonLink href={resetHref}>{t("common.resetFilters")}</ButtonLink>} />
  ) : (
    <Empty title={t("common.noRows")} />
  );

/** A list that is narrowed in the browser and has nothing left: it says so, with the way back to all of it. */
export const NoMatch = ({ onReset }: { onReset: () => void }) => (
  <Empty title={t("common.noMatch")} action={<Button onClick={onReset}>{t("common.resetFilters")}</Button>} />
);

/** Shows a list only when there is a project to list. */
export function NeedsProject({ children }: { children: ReactNode }) {
  const { choice } = useProps<{ choice: ProjectChoice }>();
  if (choice.selected) return children;
  return (
    <Empty
      title={t(choice.hasInactiveProjects ? "common.noActiveProject" : "common.noProject")}
      action={<ButtonLink href="/projects">{t("nav.projects")}</ButtonLink>}
    />
  );
}
