// SPDX-License-Identifier: AGPL-3.0-or-later
import { Download, Eye } from "lucide-react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { bytes } from "@/lib/format";
import { useNames } from "@/lib/labels";
import { ButtonLink } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Disclosure } from "@/ui/layout";
import { Notice } from "@/ui/status";
import { CopyText, Time } from "@/ui/text";
import { NumberedText } from "./numbered-text";

export interface FilePanel {
  seq: number;
  state: string;
  fileName: string;
  mediaType: string;
  sizeBytes: number;
  sha256: string;
  text: string;
  truncated: boolean;
}

export interface Panel {
  id: string;
  state: string;
  uploadedBy: string;
  uploadedAt: string | null;
  files: FilePanel[];
}

/** The states whose file can be taken from the server. */
export const downloadable = (file: FilePanel) => ["TEXT", "IMAGE", "DOWNLOAD"].includes(file.state);

export const attachmentBase = (id: string) => `/attachments/${encodeURIComponent(id)}`;

/** What a row of a list offers for its attachment; the list does not know how many files it has. */
export function attachmentActions(attachmentId: string | null) {
  if (!attachmentId) return [];
  const base = attachmentBase(attachmentId);
  return [
    { label: t("history.attachment.details"), href: `${base}/details` },
    { label: t("history.attachment.download"), href: `${base}/details?preview=false` },
  ];
}

export function FileProblem({ state }: { state: string }) {
  if (state === "NOT_CONFIGURED") return <Notice tone="warn">{t("history.attachment.notConfigured")}</Notice>;
  if (state === "UNAVAILABLE") return <Notice tone="bad">{t("history.attachment.unavailable")}</Notice>;
  return null;
}

/** The type, the size and who uploaded a file when, on one small line under its name. */
export function FileLine({ file, uploadedBy, uploadedAt }: { file: FilePanel; uploadedBy: string; uploadedAt: string | null }) {
  const names = useNames();
  return (
    <p className="text-xs break-words text-muted">
      {file.mediaType} · {bytes(file.sizeBytes)} · {names.session(uploadedBy, uploadedAt)} · <Time at={uploadedAt} />
    </p>
  );
}

/** Every file of one attachment with its download, and with its preview and facts when `preview` is asked for. */
export function AttachmentPanel({ attachment, preview }: { attachment: Panel; preview: boolean }) {
  // a phone has no room for the words beside the icons
  const named = useKit().device !== "phone";
  const base = attachmentBase(attachment.id);
  if (attachment.state === "NOT_FOUND") return <p className="text-muted">{t("history.attachment.notFound")}</p>;
  if (attachment.files.length === 0) return <FileProblem state={attachment.state} />;
  const onlyText = attachment.files.filter((file) => file.state === "TEXT").length === 1;
  const action = (text: string, file: FilePanel) =>
    named ? {
      children: (
        <>
          {text}
          <span className="sr-only">: {file.fileName}</span>
        </>
      ),
    } : { label: `${text}: ${file.fileName}` };
  return (
    <div className="divide-y rounded-lg border bg-surface">
      {attachment.files.map((file) => (
        <article key={file.seq} className="space-y-3 p-4">
          <header className={cx("flex items-center", named && "gap-2")}>
            <div className="mr-auto min-w-0">
              <h3 className="font-medium break-all">{file.fileName}</h3>
              <FileLine file={file} uploadedBy={attachment.uploadedBy} uploadedAt={attachment.uploadedAt} />
            </div>
            {downloadable(file) && (
              <>
                <ButtonLink look="ghost" href={`${base}/view?seq=${file.seq}`} icon={<Eye />} {...action(t("attachment.view"), file)} />
                <ButtonLink plain download look="ghost" href={`${base}/download?seq=${file.seq}`} icon={<Download />} {...action(t("history.attachment.download"), file)} />
              </>
            )}
          </header>
          <FileProblem state={file.state} />
          {preview && (
            <>
              {file.state === "TEXT" && (
                <Disclosure plain open={onlyText} title={t("history.attachment.text")}>
                  <NumberedText text={file.text} label={file.fileName} />
                  {file.truncated && <p className="mt-2 text-sm text-muted">{t("history.attachment.truncated")}</p>}
                </Disclosure>
              )}
              <Disclosure plain title={t("history.attachment.sha256")}>
                <CopyText text={file.sha256} />
              </Disclosure>
            </>
          )}
        </article>
      ))}
    </div>
  );
}
