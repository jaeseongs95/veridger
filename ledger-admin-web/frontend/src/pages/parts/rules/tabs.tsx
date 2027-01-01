// SPDX-License-Identifier: AGPL-3.0-or-later
import { router, usePage } from "@inertiajs/react";
import { useProps } from "@/lib/app";
import { visitUnderWay } from "@/lib/asked";
import { t } from "@/lib/i18n";
import { isOld } from "@/lib/page-state";
import { Tabs } from "@/ui/layout";
import { type Space, tabHref, type WorkProps } from "./types";

/** The tabs of a page of rules; `more` are the ones only a project has. */
export function RuleTabs({ space, more = [] }: { space: Space; more?: string[] }) {
  const { activeTab, pendingProposals, draftCount, formErrorDetail } = useProps<WorkProps>();
  const { url } = usePage();
  const counts: Record<string, number> = { publish: draftCount, proposals: pendingProposals.length };
  // the server sends what all the tabs show with each answer, so another tab is shown without asking
  const show = (tab: string) => () => {
    // an answer on its way would bring the tab that was left, a refusal belongs to the tab it was told on, and an old page is asked for
    if (visitUnderWay() || formErrorDetail || isOld()) return router.visit(tabHref(space, tab), { preserveScroll: true });
    // the other parameters stay: they say which data the page holds
    const address = new URL(url, location.href);
    address.searchParams.set("tab", tab);
    router.push({
      url: address.pathname + address.search,
      preserveState: true,
      preserveScroll: true,
      props: (current) => ({
        ...current,
        activeTab: tab,
        // told once, as after a visit
        flashKey: null,
        flashWarningKey: null,
        // the way back from confirming the sign-in once more leads to the tab that is shown
        ...(current.reauthReturnTo ? { reauthReturnTo: tabHref(space, tab) } : {}),
      }),
    });
  };
  return (
    <Tabs
      label={t("rules.tabs.label")}
      // the six tabs of a project stand side by side on a phone, so none is cut at an end of the row
      className="max-sm:justify-between max-sm:gap-2"
      tabs={["rules", "publish", "revisions", "proposals", ...more].map((tab) => ({
        label: t(tab === "proposals" ? "rules.tab.proposalsName" : `rules.tab.${tab}`),
        href: tabHref(space, tab),
        count: counts[tab] || undefined,
        current: tab === activeTab,
        onShow: show(tab),
      }))}
    />
  );
}
