// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { TextLink } from "@/ui/text";
import { AttachmentPanel, type Panel } from "../parts/records/attachment";

/** A deliverable that names these files. */
interface Owner {
  id: number;
  target: string;
  targetId: string;
  targetTitle: string | null;
}

export default function AttachmentDetailsPage() {
  const { attachment, preview, owners = [] } = useProps<{ attachment: Panel; preview: boolean; owners?: Owner[] }>();
  const { Page } = useKit();
  // files of one deliverable lead back to it; else the list is the way back
  const only = owners.length === 1 ? owners[0] : undefined;
  return (
    <Page
      title={t("history.attachment.details")}
      back={only ? { href: `/deliverables/${only.id}`, label: t("deliverable.title", only.id) } : { href: "/deliverables", label: t("nav.deliverables") }}
      description={
        owners.length > 0 && (
          <>
            {owners.map((owner) => (
              <span key={owner.id} className="block break-words">
                {/* the way back above already leads to a single owner */}
                {!only && (
                  <>
                    <TextLink inText href={`/deliverables/${owner.id}`}>{t("deliverable.title", owner.id)}</TextLink>
                    {" · "}
                  </>
                )}
                {`${label("entity", owner.target)} ${owner.targetId}${owner.targetTitle ? ` · ${owner.targetTitle}` : ""}`}
              </span>
            ))}
            <span className="block">{t("attachment.files.count", attachment.files.length)}</span>
          </>
        )
      }
    >
      <AttachmentPanel attachment={attachment} preview={preview} />
    </Page>
  );
}
