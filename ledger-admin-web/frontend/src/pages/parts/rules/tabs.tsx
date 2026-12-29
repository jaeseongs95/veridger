// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Tabs } from "@/ui/layout";
import { type Space, tabHref, type WorkProps } from "./types";

/** The tabs of a page of rules; `more` are the ones only a project has. */
export function RuleTabs({ space, more = [] }: { space: Space; more?: string[] }) {
  const { activeTab, pendingProposals, draftCount } = useProps<WorkProps>();
  const counts: Record<string, number> = { publish: draftCount, proposals: pendingProposals.length };
  return (
    <Tabs
      label={t("rules.tabs.label")}
      tabs={["rules", "publish", "revisions", "proposals", ...more].map((tab) => ({
        label: t(tab === "proposals" ? "rules.tab.proposalsName" : `rules.tab.${tab}`),
        href: tabHref(space, tab),
        count: counts[tab] || undefined,
        current: tab === activeTab,
      }))}
    />
  );
}
