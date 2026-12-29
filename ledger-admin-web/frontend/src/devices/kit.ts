// SPDX-License-Identifier: AGPL-3.0-or-later
import { type ComponentType, createContext, type ReactNode, useContext } from "react";
import type { Device, Paging } from "@/lib/types";
import type { Action } from "@/ui/menu";
import type { Option } from "@/ui/field";

export interface PageProps {
  title: string;
  /** The number of the record or another short line that belongs to the title. */
  subtitle?: ReactNode;
  description?: ReactNode;
  /** The page above this one. */
  back?: { href: string; label: string };
  /** The states of the page itself. */
  badges?: ReactNode;
  /** The one thing people come here to do. */
  primary?: Action;
  /** The other actions, the more important ones first. */
  actions?: (Action | false | null | undefined)[];
  tabs?: ReactNode;
  children?: ReactNode;
}

export interface Column<T> {
  key: string;
  header: string;
  cell: (row: T) => ReactNode;
  align?: "end";
  /** The link that sorts the whole list by this column, and how it is sorted now. */
  sort?: { href: string; ariaSort: string | null };
  /** Says nothing on this page, for example the project of a list of one project. */
  hidden?: boolean;
  /** Only a desktop has the room for it. */
  desktopOnly?: boolean;
  /** Takes the width that the other columns leave and cuts its text at one line. */
  main?: boolean;
}

export interface RecordsProps<T> {
  /** What the list is of, for screen readers. */
  label: string;
  rows: T[];
  rowKey: (row: T) => string | number;
  /** The page of a row, opened by its title. */
  href?: (row: T) => string | null;
  columns: Column<T>[];
  /** How a phone shows a row: what it is, its state and at most three short facts. */
  item: (row: T) => { title: ReactNode; subtitle?: ReactNode; status?: ReactNode; facts?: ReactNode[] };
  /** What can be done with a row. */
  actions?: (row: T) => (Action | false | null | undefined)[];
  /** Marks rows for one change of many. */
  selection?: { selected: ReadonlySet<string | number>; toggle: (key: string | number) => void; name: (row: T) => string; /** Rows that the change does not fit have no box. */ can?: (row: T) => boolean };
  empty: ReactNode;
}

export type Filter =
  | { type: "select"; name: string; label: string; value: string | null; options: Option[]; /** Always has a value, so it never counts as narrowing the list. */ required?: boolean }
  | { type: "text"; name: string; label: string; value: string | null; placeholder?: string }
  | { type: "check"; name: string; label: string; value: boolean }
  | { type: "dates"; name: "dates"; label: string; field: string | null; from: string | null; to: string | null; /** The list has one kind of date. */ single?: boolean };

export interface FiltersProps {
  /** The path of the list. */
  path: string;
  filters: Filter[];
  /** The text the list is searched by; it stands first. */
  search?: { name: string; label: string; value: string | null };
  /** A filter of its own kind, after the others. */
  children?: ReactNode;
  /** Parameters that a change of a filter keeps, such as the project and the sorting. */
  keep?: Record<string, string | number | null | undefined>;
}

export interface DetailProps {
  /** The properties of the record: its state, its people, its dates. */
  aside: ReactNode;
  children: ReactNode;
}

/** The parts that every kind of device builds in its own way. A page uses them and stays one file where its content is the same. */
export interface Kit {
  device: Device;
  /** Fingers use it: larger targets and 16px inputs. */
  touch: boolean;
  /** Dialogs come from the bottom of the screen. */
  sheet: boolean;
  Shell: ComponentType<{ children: ReactNode }>;
  Page: ComponentType<PageProps>;
  Filters: ComponentType<FiltersProps>;
  Records: <T>(props: RecordsProps<T>) => ReactNode;
  Pager: ComponentType<{ paging: Paging; total?: number | null; shown: number; /** The choices for the rows of a page. */ sizes?: number[] }>;
  Detail: ComponentType<DetailProps>;
}

export const KitContext = createContext<Kit | null>(null);

export function useKit(): Kit {
  const kit = useContext(KitContext);
  if (!kit) throw new Error("a page is shown without the kit of its device");
  return kit;
}
