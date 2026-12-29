// SPDX-License-Identifier: AGPL-3.0-or-later
// What the lists of records have in common: their filters, their columns and the page without a project.
import type { ReactNode } from "react";
import type { Column, Filter } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { type LabelKind, label, localName } from "@/lib/labels";
import type { CodeValue, DateFilter, DateSort, ListPage, Paging, ProjectChoice } from "@/lib/types";
import { ButtonLink } from "@/ui/button";
import type { Option } from "@/ui/field";
import { Empty } from "@/ui/layout";
import { Code, None, Time } from "@/ui/text";
import { anyOption } from "./filters";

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
export const valueOptions = (kind: LabelKind, values: string[]): Option[] => [anyOption(), ...values.map((value) => ({ value, label: label(kind, value) }))];

export const codeOptions = (codes: CodeValue[]): Option[] => [anyOption(), ...codes.map((code) => ({ value: code.code, label: localName(code.nameKo, code.nameEn, code.code) }))];

export function milestoneFilter({ milestoneOptions, milestoneListed }: MilestoneOptions, value: string | null): Filter {
  const options = [anyOption(), ...milestoneOptions.map((name) => ({ value: name, label: name }))];
  // the address may name a milestone that the project does not have; it stays visible, because it narrows the list
  if (value && !milestoneListed) options.push({ value, label: value });
  return { type: "select", name: "milestone", label: t("milestones.column"), value, options };
}

export const datesFilter = (dates: DateFilter, single?: boolean): Filter => ({ type: "dates", name: "dates", label: t("dates.range"), field: dates.dateField, from: dates.dateFrom, to: dates.dateTo, single });

export const idColumn = <T extends { id: string }>(): Column<T> => ({ key: "id", header: t("col.id"), cell: (row) => <Code className="text-muted">{row.id}</Code> });

/** The latest of the milestones and how many more there are; the server gives the latest first. */
export const latestMilestone = ([latest, ...others]: string[]): string => [latest, others.length > 0 && t("tests.cases.milestonesMore", others.length)].filter(Boolean).join(" ");

export const milestoneColumn = <T extends { milestones: string[] }>(): Column<T> => ({
  key: "milestones",
  header: t("milestones.column"),
  cell: (row) => (row.milestones.length ? <span title={row.milestones.join(", ")} className="block max-w-36 truncate @max-3xl:max-w-28">{latestMilestone(row.milestones)}</span> : <None />),
});

export const updatedColumn = <T extends { updatedAt: string }>(sort?: DateSort): Column<T> => ({ key: "updated", header: t("col.updated"), sort, wideOnly: true, cell: (row) => <Time at={row.updatedAt} className="text-muted" /> });

export const createdColumn = <T extends { createdAt: string }>(sort?: DateSort): Column<T> => ({ key: "created", header: t("col.created"), sort, desktopOnly: true, cell: (row) => <Time at={row.createdAt} className="text-muted" /> });

/** Why a list has no rows: nothing was recorded yet, or the filters let nothing through. */
export const EmptyList = ({ filtered, resetHref }: { filtered: boolean; resetHref: string }) =>
  filtered ? <Empty title={t("common.noMatch")} action={<ButtonLink href={resetHref}>{t("common.resetFilters")}</ButtonLink>} /> : <Empty title={t("common.noRows")} />;

/** Shows a list only when there is a project to list. */
export function NeedsProject({ children }: { children: ReactNode }) {
  const { choice } = useProps<{ choice: ProjectChoice }>();
  if (choice.selected) return children;
  return <Empty title={t(choice.hasInactiveProjects ? "common.noActiveProject" : "common.noProject")} action={<ButtonLink href="/projects">{t("nav.projects")}</ButtonLink>} />;
}
