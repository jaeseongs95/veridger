// SPDX-License-Identifier: AGPL-3.0-or-later
import { usePage } from "@inertiajs/react";
import { ChevronsUpDown, Menu as MenuIcon, Settings } from "lucide-react";
import { type ReactNode, useEffect, useRef, useState } from "react";
import { t } from "@/lib/i18n";
import { Pager } from "@/records/pager";
import { RecordTable } from "@/records/table";
import { Button } from "@/ui/button";
import { Choices } from "@/ui/choices";
import { Menu } from "@/ui/menu";
import { PageRefusal } from "@/ui/refusal";
import { BarFilters } from "../bar-filters";
import { PageHead } from "../head";
import { Detail } from "../detail";
import { Finder } from "../finder";
import type { Kit, PageProps, RecordsProps } from "../kit";
import { NavPanel } from "../nav-panel";
import { groupLabel, navHref, navLabel } from "../nav";
import { Flash, Logo, MAIN_ID, SkipLink, useNav, useProjectSwitch, useSettings } from "../shared";
import { Link } from "@/ui/link";

/** The places of the daily work as icons with their names; the rest opens from the button above them. */
function Rail({ openMenu }: { openMenu: () => void }) {
  const { groups, current, project } = useNav();
  const daily = groups.slice(0, 2);
  // a page of the other places stands at the end, under the name of its own group, so the rail always says where the reader is
  const elsewhere = current && groups.slice(2).find((group) => group.items.includes(current));
  const shown = elsewhere ? [...daily, { ...elsewhere, items: [current] }] : daily;
  const rail = useRef<HTMLElement>(null);
  // the item of the page is in sight in a short window too, as in the menu of a desktop
  useEffect(() => {
    rail.current?.querySelector("[aria-current]")?.scrollIntoView({ block: "nearest" });
  }, [current]);
  return (
    <aside ref={rail} className="sticky top-0 flex h-dvh w-20 shrink-0 flex-col items-center gap-1 overflow-y-auto border-r bg-sunken py-3 [scrollbar-width:none]">
      <Button
        look="ghost"
        label={t("nav.menu.open")}
        icon={<MenuIcon />}
        onClick={openMenu}
      />
      <nav aria-label={t("nav.bottom.label")} className="contents">
        {shown.map((group) => (
          <ul key={group.key} aria-label={groupLabel(group)} className="flex w-full flex-col items-center gap-1 border-t pt-2 first:border-t-0">
            {group.items.map((item) => (
              <li key={item.key}>
                <Link
                  href={navHref(item, project)}
                  aria-current={item === current ? "page" : undefined}
                  className="grid min-h-14 w-19 place-content-center justify-items-center gap-1 rounded-md text-center text-xs text-muted aria-[current]:bg-surface aria-[current]:font-medium aria-[current]:text-ink aria-[current]:shadow-[0_0_0_1px_var(--line)]"
                >
                  <item.icon aria-hidden="true" className="size-5" />
                  {/* a long name takes a second line instead of losing its end */}
                  <span className="line-clamp-2 max-w-19 break-words">{navLabel(item)}</span>
                </Link>
              </li>
            ))}
          </ul>
        ))}
      </nav>
    </aside>
  );
}

function TopBar() {
  const { app } = useNav();
  const shown = useProjectSwitch();
  const { themes, devices, help, signOut } = useSettings();
  return (
    // a text twice as large still fits: the name of the product keeps its room, the project gives way, and the bar may grow
    <div className="sticky top-0 z-20 flex min-h-14 flex-wrap items-center gap-x-3 border-b bg-canvas/95 px-6 backdrop-blur-sm">
      <Link href="/" className="flex min-h-11 shrink-0 items-center gap-2.5 font-semibold whitespace-nowrap">
        <Logo className="size-6" />
        Veridger
      </Link>
      <div className="flex min-w-12 flex-1">
        {shown && shown.choices.length < 2 && (
          <p title={shown.name} className="min-w-0 truncate px-3 font-medium">
            {shown.name}
          </p>
        )}
        {shown && shown.choices.length > 1 && (
          <Choices
            label={t("ui.switchProject")}
            trigger={
              <button type="button" title={shown.name} className="flex h-11 min-w-0 items-center gap-2 rounded-md px-3 font-medium hover:bg-hover">
                <span className="truncate">{shown.name}</span>
                <ChevronsUpDown aria-hidden="true" className="size-4 shrink-0 text-muted" />
              </button>
            }
            choices={shown.choices}
          />
        )}
      </div>
      <Finder />
      <Menu
        label={t("ui.account")}
        trigger={<Button look="ghost" label={t("ui.account")} icon={<Settings />} />}
        actions={[...themes, ...devices, { label: t("ui.help"), href: help, plain: true }, { label: t("ui.source"), href: app.sourceUrl, plain: true }, app.signedIn && { label: t("nav.logout"), onSelect: signOut }]}
      />
    </div>
  );
}

function Shell({ children }: { children: ReactNode }) {
  const [menu, setMenu] = useState(false);
  const { url } = usePage();
  useEffect(() => setMenu(false), [url]);
  return (
    <div className="flex">
      <SkipLink />
      <Rail openMenu={() => setMenu(true)} />
      <div className="min-w-0 flex-1">
        <TopBar />
        <main id={MAIN_ID} tabIndex={-1} className="outline-none">
          {children}
        </main>
      </div>
      <NavPanel open={menu} onClose={() => setMenu(false)} />
      <Flash className="fixed inset-x-6 bottom-6 z-50 mx-auto max-w-120" />
    </div>
  );
}

function Page({ tabs, children, ...head }: PageProps) {
  return (
    <div className="space-y-5 px-6 py-6">
      <PageHead {...head} shown={1} />
      <PageRefusal />
      {tabs}
      {children}
    </div>
  );
}

export const kit: Kit = {
  device: "tablet",
  touch: true,
  sheet: false,
  Shell,
  Page,
  Filters: BarFilters,
  Records: <T,>(props: RecordsProps<T>) => <RecordTable {...props} tall top="top-14" />,
  Pager,
  Detail,
};
