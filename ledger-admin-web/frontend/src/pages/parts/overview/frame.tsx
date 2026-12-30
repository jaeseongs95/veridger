// SPDX-License-Identifier: AGPL-3.0-or-later
// What the overview of every device has: the MCP server, the work breakdown behind its button and the empty states.
import { ChartColumn, Plus } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Empty } from "@/ui/layout";
import { Badge, Notice } from "@/ui/status";
import { StatusCounts } from "./status";
import type { OverviewProps } from "./types";

/** `children` places the parts of a ledger that has items. */
export function OverviewFrame({ children }: { children: ReactNode }) {
  const { Page, device } = useKit();
  const { overview, console: counts } = useProps<OverviewProps>();
  const [breakdown, setBreakdown] = useState(false);
  const filled = overview.projects.length > 0 && counts.totalItems > 0;
  const links = (first: [string, string], second: [string, string], icon?: ReactNode) => (
    <div className="flex flex-wrap justify-center gap-2">
      <ButtonLink look="primary" href={first[0]} icon={icon}>
        {t(first[1])}
      </ButtonLink>
      <ButtonLink href={second[0]}>{t(second[1])}</ButtonLink>
    </div>
  );
  return (
    <Page
      title={t("nav.overview")}
      // the head of a phone has room for icons only, and this one says nothing by itself: without it the name stands in the menu
      actions={[filled && { label: t("overview.stats"), icon: device === "phone" ? undefined : <ChartColumn />, onSelect: () => setBreakdown(true) }]}
      badges={
        overview.mcp.state !== "DOWN" && (
          <Badge state={overview.mcp.state}>
            {t("overview.mcp")} · {label("mcpState", overview.mcp.state)}
          </Badge>
        )
      }
    >
      {overview.mcp.state === "DOWN" && (
        <Notice tone="bad" alert title={`${t("overview.mcp")}: ${label("mcpState", "DOWN")}`}>
          {overview.mcp.reason !== "NONE" && label("mcpReason", overview.mcp.reason)}
        </Notice>
      )}
      {overview.projects.length === 0 ? (
        <Empty title={t("overview.empty.noProjectsTitle")} action={links(["/projects", "overview.empty.createProject"], ["/grants", "overview.empty.manageGrants"], <Plus />)}>
          {t("overview.empty.noProjectsHelp")}
        </Empty>
      ) : counts.totalItems === 0 ? (
        <Empty title={t("overview.empty.noItemsTitle")} action={links(["/grants", "overview.empty.manageGrants"], ["/projects", "nav.projects"])}>
          {t("overview.empty.noItemsHelp")}
        </Empty>
      ) : (
        children
      )}
      <Dialog open={breakdown} onClose={() => setBreakdown(false)} title={t("overview.stats")} wide>
        <StatusCounts />
      </Dialog>
    </Page>
  );
}
