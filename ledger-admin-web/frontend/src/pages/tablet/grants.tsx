// SPDX-License-Identifier: AGPL-3.0-or-later
// The list; the chosen session opens in a panel at the right, which steps aside for the dialog of a task.
import { router } from "@inertiajs/react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Dialog } from "@/ui/dialog";
import { Detail, MissingSession } from "../parts/grants/detail";
import { SessionList } from "../parts/grants/list";
import { type GrantsProps, sessionLabel } from "../parts/grants/model";
import { useTasks } from "../parts/grants/tasks";

export default function GrantsPage() {
  const { Page } = useKit();
  const { sessionDetail, selectionRequested, listHref } = useProps<GrantsProps>();
  const { task, setTask, dialog, page } = useTasks();
  return (
    <Page {...page}>
      <SessionList />
      <Dialog
        side
        open={selectionRequested && task === null}
        onClose={() => router.get(listHref, {}, { preserveState: true, preserveScroll: true })}
        title={sessionDetail ? sessionLabel(sessionDetail.label, sessionDetail.session.author) : t("grants.detail.title")}
      >
        {sessionDetail ? <Detail detail={sessionDetail} onTask={setTask} heading={false} /> : <MissingSession />}
      </Dialog>
      {dialog}
    </Page>
  );
}
