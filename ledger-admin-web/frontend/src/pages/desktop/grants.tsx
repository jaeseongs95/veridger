// SPDX-License-Identifier: AGPL-3.0-or-later
// The sessions at the left, the chosen one at the right.
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Card } from "@/ui/layout";
import { Detail, MissingSession } from "../parts/grants/detail";
import { SessionList } from "../parts/grants/list";
import type { GrantsProps } from "../parts/grants/model";
import { useTasks } from "../parts/grants/tasks";

export default function GrantsPage() {
  const { Page } = useKit();
  const { sessionDetail, selectionRequested } = useProps<GrantsProps>();
  const { setTask, dialog, page } = useTasks();
  return (
    <Page {...page}>
      <div className="grid items-start gap-6 max-lg:grid-cols-[minmax(0,1fr)] lg:grid-cols-[minmax(0,5fr)_minmax(0,6fr)]">
        <SessionList />
        <section aria-label={t("grants.detail.title")} className="min-w-0">
          {sessionDetail ? (
            <Card>
              <Detail key={sessionDetail.session.author} detail={sessionDetail} onTask={setTask} />
            </Card>
          ) : selectionRequested ? (
            <MissingSession />
          ) : (
            <p className="pt-1.5 text-muted">{t("grants.detail.choose")}</p>
          )}
        </section>
      </div>
      {dialog}
    </Page>
  );
}
