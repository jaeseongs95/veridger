// SPDX-License-Identifier: AGPL-3.0-or-later
// The list, or the whole screen for the session that the address names.
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Detail, MissingSession } from "../parts/grants/detail";
import { SessionList } from "../parts/grants/list";
import { type GrantsProps, sessionLabel } from "../parts/grants/model";
import { useTasks } from "../parts/grants/tasks";

export default function GrantsPage() {
  const { Page } = useKit();
  const { sessionDetail, selectionRequested, listHref } = useProps<GrantsProps>();
  const { setTask, dialog, page } = useTasks();
  if (!selectionRequested) {
    return (
      <Page {...page}>
        <SessionList />
        {dialog}
      </Page>
    );
  }
  return (
    <Page title={sessionDetail ? sessionLabel(sessionDetail.label, sessionDetail.session.author) : t("grants.detail.title")} back={{ href: listHref, label: t("grants.sessions.title") }}>
      {sessionDetail ? <Detail detail={sessionDetail} onTask={setTask} heading={false} /> : <MissingSession />}
      {dialog}
    </Page>
  );
}
