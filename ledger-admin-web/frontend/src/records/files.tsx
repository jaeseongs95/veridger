// SPDX-License-Identifier: AGPL-3.0-or-later
import { Download, FileText } from "lucide-react";
import { useApp } from "@/lib/app";
import { t } from "@/lib/i18n";
import { ButtonLink } from "@/ui/button";
import { useFew } from "@/ui/more";
import { TextLink } from "@/ui/text";
import type { AttachedFile } from "./item/types";

/** The files that the server keeps for a record: a name opens the file, and the arrow downloads it. */
export function AttachedFiles({ attachmentId, files }: { attachmentId: string | null; files: AttachedFile[] | undefined }) {
  const { attachments } = useApp();
  const { shown, more } = useFew(files ?? [], 5);
  if (!attachmentId) return null;
  if (!files?.length) return <p className="text-sm text-muted">{t(attachments ? "history.attachment.unavailable" : "history.attachment.notConfigured")}</p>;
  const base = `/attachments/${encodeURIComponent(attachmentId)}`;
  return (
    <>
      <ul className="divide-y rounded-md border">
        {shown.map((file) => (
          <li key={file.seq} className="flex items-center gap-2 py-1 pr-1 pl-3">
            <FileText aria-hidden="true" className="size-4 shrink-0 text-muted" />
            <TextLink href={`${base}/view?seq=${file.seq}`} className="min-w-0 flex-1 py-1 break-all touch:flex touch:min-h-11 touch:items-center">
              {file.fileName}
            </TextLink>
            <ButtonLink plain download look="ghost" href={`${base}/download?seq=${file.seq}`} label={`${t("history.attachment.download")}: ${file.fileName}`} icon={<Download />} />
          </li>
        ))}
      </ul>
      {more}
    </>
  );
}
