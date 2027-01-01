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
  /** Gives way early where the table does not fit its box; the settings of the columns tell so and bring it back. */
  desktopOnly?: boolean;
  /** Its text may take a second line where the list is narrow, as on an upright tablet. */
  wrap?: boolean;
  /** Gives way first of all where the table does not fit its box. */
  largeOnly?: boolean;
  /** Gives way before the {@link Column.desktopOnly} ones. */
  wideOnly?: boolean;
  /** Takes the width that the other columns leave and cuts its text at one line. */
  main?: boolean;
  /** Says what the row is about, such as its time or its actions: a list that has no room leaves out the other columns first, and this one only last. */
  essential?: boolean;
}

export interface RecordsProps<T> {
  /** The server divides the list into pages; any other long list shows its first rows and a button for more. */
  paged?: boolean;
  /** Names the list where the browser keeps its columns: lower case letters, digits and hyphens, the same for good. */
  name: string;
  /** What the list is of, for screen readers. */
  label: string;
  rows: T[];
  rowKey: (row: T) => string | number;
  /** The page of a row, opened by its title. */
  href?: (row: T) => string | null;
  /** Opens the row in a popup, for what has no page of its own. */
  onOpen?: (row: T) => void;
  columns: Column<T>[];
  /** A table of a few columns that needs no settings of them. */
  plain?: boolean;
  /** How a phone shows a row: what it is, its state and at most three short facts. */
  item: (row: T) => { title: ReactNode; subtitle?: ReactNode; status?: ReactNode; facts?: ReactNode[] };
  /** What can be done with a row. */
  actions?: (row: T) => (Action | false | null | undefined)[];
  /** Marks rows for one change of many. */
  selection?: {
    selected: ReadonlySet<string | number>;
    toggle: (key: string | number) => void;
    name: (row: T) => string;
    /** Rows that the change does not fit have no box. */
    can?: (row: T) => boolean;
    /** Selects or clears these rows at once; with it the head of the list has a box for all the rows of the page. */
    setAll?: (keys: (string | number)[], on: boolean) => void;
  };
  empty: ReactNode;
}

/** `more`: seldom used, so a bar keeps it behind a button until it has a value. */
export type Filter = { more?: boolean } & (
  | {
      type: "select";
      name: string;
      label: string;
      /** A text, or a list of texts for a filter of several values. */
      value: string | string[] | null;
      options: Option[];
      /** Always has a value, so it never counts as narrowing the list. */
      required?: boolean;
      /** Several values can be chosen; a row passes with any of them. */
      multiple?: boolean;
    }
  | { type: "text"; name: string; label: string; value: string | null; placeholder?: string }
  | { type: "check"; name: string; label: string; value: boolean }
  | { type: "dates"; name: "dates"; label: string; field: string | null; from: string | null; to: string | null; /** The list has one kind of date. */ single?: boolean }
);

export interface FiltersProps {
  /** The path of the list. */
  path: string;
  filters: Filter[];
  /** The text the list is searched by; it stands first. */
  search?: { name: string; label: string; value: string | null };
  /** A filter of its own kind, after the others. */
  children?: ReactNode;
  /** Parameters that a change of a filter keeps, such as the project and the sorting. */
  keep?: Record<string, string | number | string[] | null | undefined>;
  /** The parameters of a filter of its own (see `children`): they narrow the list too, and a reset clears them. */
  own?: Record<string, string | string[] | null | undefined>;
}

export interface Panel {
  key: string;
  title: string;
  icon?: ReactNode;
  /** What the button already tells, such as how many there are. */
  hint?: ReactNode;
  /** Shown in a popup; `onSelect` opens a popup of its own instead. */
  content?: ReactNode;
  onSelect?: () => void;
  /** Its content is a list. */
  wide?: boolean;
}

export interface DetailProps {
  /** The properties of the record: its people, its dates. They open from a button. */
  aside: ReactNode;
  /** What else belongs to the record, each behind a button of its own before the one of the properties. */
  panels?: (Panel | false | null | undefined)[];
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
  Pager: ComponentType<{ paging: Paging; total?: number | null; shown: number; /** The choices for the rows of a page. */ sizes?: number[]; /** The list is a part of the page of a record or a milestone. */ part?: boolean }>;
  Detail: ComponentType<DetailProps>;
}

export const KitContext = createContext<Kit | null>(null);

export function useKit(): Kit {
  const kit = useContext(KitContext);
  if (!kit) throw new Error("a page is shown without the kit of its device");
  return kit;
}
