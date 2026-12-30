// SPDX-License-Identifier: AGPL-3.0-or-later
// The sessions at the left, the chosen one at the right.
import { ChevronLeft } from "lucide-react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { ButtonLink } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Card } from "@/ui/layout";
import { Detail, MissingSession } from "../parts/grants/detail";
import { SessionList } from "../parts/grants/list";
import type { GrantsProps } from "../parts/grants/model";
import { useTasks } from "../parts/grants/tasks";

export default function GrantsPage() {
  const { Page } = useKit();
  const { sessionDetail, selectionRequested, listHref } = useProps<GrantsProps>();
  const { setTask, dialog, page } = useTasks();
  // with nothing chosen the list takes the whole width: half of the screen for one sentence cut the names of the list
  const chosen = !!sessionDetail || selectionRequested;
  return (
    <Page {...page}>
      <div className={cx("grid grid-cols-[minmax(0,1fr)] items-start gap-6", chosen && "lg:grid-cols-2")}>
        {/* a narrow window, such as a zoomed one, has no room beside the list: the chosen session takes its place */}
        <div className={cx("min-w-0", chosen && "max-lg:hidden")}>
          <SessionList compact={chosen} />
        </div>
        {/* beside the list the detail stays on the screen and scrolls by itself */}
        <section aria-label={t("grants.detail.title")} className={cx("min-w-0", chosen ? "lg:sticky lg:top-4 lg:max-h-[calc(100dvh-2rem)] lg:overflow-y-auto" : "-order-1")}>
          {chosen && (
            <ButtonLink href={listHref} className="mb-3 lg:hidden" icon={<ChevronLeft />}>
              {t("grants.detail.backToList")}
            </ButtonLink>
          )}
          {sessionDetail ? (
            <Card>
              <Detail key={sessionDetail.session.author} detail={sessionDetail} onTask={setTask} />
            </Card>
          ) : selectionRequested ? (
            <MissingSession />
          ) : (
            <p className="text-muted">{t("grants.detail.choose")}</p>
          )}
        </section>
      </div>
      {dialog}
    </Page>
  );
}
