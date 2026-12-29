// SPDX-License-Identifier: AGPL-3.0-or-later
import {
  BookOpenText, ChartNoAxesColumn, CircleDot, CircleUser, ClipboardCheck, Database, Eye, FileText, Flag, FlaskConical, FolderKanban, History, KeyRound, LayoutDashboard, Link2,
  ListChecks, type LucideIcon, Package, Paperclip, RefreshCw, ScrollText, ShieldCheck, SquareCheckBig,
} from "lucide-react";
import type { AppInfo, BaseProps, ProjectChoice, ProjectView } from "@/lib/types";
import { t } from "@/lib/i18n";
import { href } from "@/lib/links";

export interface NavItem {
  key: string;
  path: string;
  icon: LucideIcon;
  /** The page is about one project, so its link keeps the chosen one. */
  project?: boolean;
  /** The page can also show all projects at once. */
  anyProject?: boolean;
  /** Other paths that belong to the item. */
  also?: string[];
}

export interface NavGroup {
  key: string;
  items: NavItem[];
}

const GROUPS: NavGroup[] = [
  {
    key: "work",
    items: [
      { key: "overview", path: "/", icon: LayoutDashboard, project: true, anyProject: true },
      { key: "milestones", path: "/milestones", icon: Flag, project: true, also: ["/tests/runs"] },
      { key: "issues", path: "/issues", icon: CircleDot, project: true },
      { key: "specs", path: "/specs", icon: FileText, project: true },
      { key: "tasks", path: "/tasks", icon: SquareCheckBig, project: true },
    ],
  },
  {
    key: "quality",
    items: [
      { key: "tests", path: "/tests", icon: FlaskConical, project: true },
      { key: "coverage", path: "/coverage", icon: ChartNoAxesColumn, project: true },
      { key: "purposes", path: "/purposes", icon: ListChecks, project: true },
      { key: "verifications", path: "/verifications", icon: ClipboardCheck, project: true, anyProject: true },
      { key: "reviews", path: "/reviews", icon: Eye, project: true, anyProject: true },
    ],
  },
  {
    key: "records",
    items: [
      { key: "deliverables", path: "/deliverables", icon: Package, project: true, anyProject: true, also: ["/attachments/"] },
      { key: "adrs", path: "/adrs", icon: BookOpenText, project: true },
      { key: "history", path: "/history", icon: History, project: true, anyProject: true },
    ],
  },
  {
    key: "management",
    items: [
      { key: "projects", path: "/projects", icon: FolderKanban },
      { key: "rule-sets", path: "/rule-sets", icon: ScrollText },
      { key: "grants", path: "/grants", icon: ShieldCheck },
      { key: "oauth", path: "/oauth", icon: Link2 },
    ],
  },
  {
    key: "system",
    items: [
      { key: "attachments", path: "/attachments", icon: Paperclip },
      { key: "driver", path: "/driver", icon: Database },
      { key: "passkeys", path: "/passkeys", icon: KeyRound },
      { key: "sessions", path: "/sessions", icon: CircleUser },
      { key: "updates", path: "/updates", icon: RefreshCw },
    ],
  },
];

/** The menu of this installation: the setup mode has nothing but the driver. */
export function navGroups(app: AppInfo): NavGroup[] {
  if (app.console) return GROUPS;
  return GROUPS.map((group) => ({ ...group, items: group.items.filter((item) => item.key === "driver") })).filter((group) => group.items.length > 0);
}

export const navLabel = (item: NavItem) => t(`nav.${item.key}`);
export const groupLabel = (group: NavGroup) => t(`nav.group.${group.key}`);

/** The item of the menu that a page belongs to: the one with the longest path that the address starts with. */
export function currentItem(groups: NavGroup[], url: string): NavItem | undefined {
  const path = url.split(/[?#]/, 1)[0] ?? "/";
  // a start that ends with a slash means only the pages below it
  const fits = (start: string) => path === start || (start !== "/" && path.startsWith(start.endsWith("/") ? start : `${start}/`));
  let best: NavItem | undefined;
  let length = 0;
  for (const item of groups.flatMap((group) => group.items)) {
    for (const start of [item.path, ...(item.also ?? [])]) {
      if (fits(start) && start.length > length) {
        best = item;
        length = start.length;
      }
    }
  }
  return best;
}

export const navHref = (item: NavItem, project: string | null) => (item.project ? href(item.path, { project }) : item.path);

const KEY = "veridger.project";

/** Where a page may say which project it shows. */
export type PageProjects = BaseProps & {
  choice?: ProjectChoice;
  overview?: { project: string | null; projects: ProjectView[] };
  allProjectsToken?: string;
  filter?: { project?: string | null };
};

/** The project that a page is about: the chosen one of a list, or the one of the record on the page. */
export function projectOf({ app, choice, ...page }: PageProjects): string | null {
  if (page.overview) return page.overview.project;
  if (choice) return choice.selected;
  const known = (value: unknown): value is string => typeof value === "string" && value in app.projects;
  if (known(page.projectId)) return page.projectId;
  for (const part of Object.values(page)) {
    if (typeof part !== "object" || part === null || Array.isArray(part)) continue;
    const { projectId, project } = part as { projectId?: unknown; project?: unknown };
    if (known(projectId)) return projectId;
    if (known(project)) return project;
  }
  return null;
}

/** The project the person works on: the one of the page, else the last one a page had. */
export function rememberedProject(present: string | null): string | null {
  try {
    if (present) sessionStorage.setItem(KEY, present);
    return present ?? sessionStorage.getItem(KEY);
  } catch (failure) {
    console.error("the last project could not be kept or read", failure); // the storage is blocked
    return present;
  }
}
