// SPDX-License-Identifier: AGPL-3.0-or-later
import { Link } from "@inertiajs/react";
import { ChevronsUpDown, Monitor, Settings } from "lucide-react";
import type { ReactNode } from "react";
import { t } from "@/lib/i18n";
import { Pager } from "@/records/pager";
import { RecordTable } from "@/records/table";
import { Button } from "@/ui/button";
import { Menu } from "@/ui/menu";
import { PageRefusal } from "@/ui/refusal";
import { BarFilters } from "../bar-filters";
import { PageHead } from "../head";
import type { DetailProps, Kit, PageProps, RecordsProps } from "../kit";
import { groupLabel, navHref, navLabel } from "../nav";
import { Flash, Logo, SkipLink, useNav, useProjectSwitch, useSettings } from "../shared";

function ProjectSwitch() {
  const shown = useProjectSwitch();
  if (!shown) return null;
  if (shown.choices.length < 2) return <p className="truncate px-2.5 text-sm font-medium">{shown.name}</p>;
  return (
    <Menu
      label={t("ui.switchProject")}
      trigger={
        <button type="button" className="flex h-9 w-full items-center gap-2 rounded-md border bg-surface px-2.5 text-left text-sm font-medium hover:bg-hover">
          <span className="min-w-0 flex-1 truncate">{shown.name}</span>
          <ChevronsUpDown aria-hidden="true" className="size-4 text-muted" />
        </button>
      }
      actions={shown.choices}
    />
  );
}

function Sidebar() {
  const { app, groups, current, project } = useNav();
  const { themes, devices, signOut } = useSettings();
  return (
    <aside className="sticky top-0 flex h-dvh w-60 shrink-0 flex-col border-r bg-sunken">
      <Link href="/" className="flex h-14 shrink-0 items-center gap-2.5 px-4 text-md font-semibold">
        <Logo className="size-6" />
        Veridger
      </Link>
      <div className="px-3 pb-2">
        <ProjectSwitch />
      </div>
      <nav aria-label={t("nav.label")} className="min-h-0 flex-1 space-y-4 overflow-y-auto px-3 py-2 [scrollbar-width:thin]">
        {groups.map((group) => (
          <div key={group.key}>
            <p className="px-2.5 pb-1 text-xs font-medium text-muted">{groupLabel(group)}</p>
            <ul>
              {group.items.map((item) => (
                <li key={item.key}>
                  <Link
                    href={navHref(item, project)}
                    aria-current={item === current ? "page" : undefined}
                    className="flex h-8 items-center gap-2.5 rounded-md px-2.5 text-sm text-ink/80 hover:bg-hover hover:text-ink aria-[current]:bg-surface aria-[current]:font-medium aria-[current]:text-ink aria-[current]:shadow-[0_0_0_1px_var(--line)]"
                  >
                    <item.icon aria-hidden="true" className="size-4 shrink-0 text-muted" />
                    <span className="truncate">{navLabel(item)}</span>
                  </Link>
                </li>
              ))}
            </ul>
          </div>
        ))}
      </nav>
      <div className="flex items-center gap-1 border-t px-3 py-2">
        <span className="flex-1 px-2.5 text-xs text-muted">{t("ui.version", app.version)}</span>
        <Menu label={t("viewMode.label")} trigger={<Button look="ghost" label={t("viewMode.label")} icon={<Monitor />} />} actions={devices} />
        <Menu
          label={t("ui.account")}
          trigger={<Button look="ghost" label={t("ui.account")} icon={<Settings />} />}
          actions={[...themes, { label: t("ui.source"), href: app.sourceUrl, plain: true }, app.signedIn && { label: t("nav.logout"), onSelect: signOut }]}
        />
      </div>
    </aside>
  );
}

function Shell({ children }: { children: ReactNode }) {
  return (
    <div className="flex">
      <SkipLink />
      <Sidebar />
      <main id="main" tabIndex={-1} className="min-h-dvh min-w-0 flex-1 outline-none">
        {children}
      </main>
      <Flash className="fixed right-6 bottom-6 z-50 w-96" />
    </div>
  );
}

/** The content grows with the screen up to 1680px; a wider screen keeps it in the middle. */
function Page({ tabs, children, ...head }: PageProps) {
  return (
    <div className="mx-auto max-w-420 space-y-5 px-8 py-7">
      <PageHead {...head} shown={2} />
      <PageRefusal />
      {tabs}
      {children}
    </div>
  );
}

/** The text of the record, and its properties always in sight at the right. */
function Detail({ aside, children }: DetailProps) {
  return (
    <div className="grid grid-cols-[minmax(0,1fr)_320px] items-start gap-10">
      <div className="min-w-0 space-y-8">{children}</div>
      <aside aria-label={t("item.metadata")} className="sticky top-7 max-h-[calc(100dvh-56px)] space-y-6 overflow-y-auto rounded-lg border bg-surface p-5">
        {aside}
      </aside>
    </div>
  );
}

export const kit: Kit = {
  device: "desktop",
  touch: false,
  sheet: false,
  Shell,
  Page,
  Filters: BarFilters,
  Records: <T,>(props: RecordsProps<T>) => <RecordTable {...props} top="top-0" />,
  Pager,
  Detail,
};
