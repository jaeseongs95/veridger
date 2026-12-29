// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { AttachmentPanel, type Panel } from "../parts/records/attachment";

export default function AttachmentDetailsPage() {
  const { attachment, preview } = useProps<{ attachment: Panel; preview: boolean }>();
  const { Page } = useKit();
  return (
    <Page title={t("history.attachment.details")} back={{ href: "/deliverables", label: t("nav.deliverables") }}>
      <AttachmentPanel attachment={attachment} preview={preview} />
    </Page>
  );
}
