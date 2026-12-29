// SPDX-License-Identifier: AGPL-3.0-or-later
import { Download, Eye } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { bytes } from "@/lib/format";
import { useNames } from "@/lib/labels";
import { ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Notice, Status } from "@/ui/status";
import { CopyText, None, Time } from "@/ui/text";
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

const stateKey = (state: string) =>
  state === "UNAVAILABLE" ? "history.attachment.state.UNAVAILABLE" : state === "NOT_CONFIGURED" ? "history.attachment.state.NOT_CONFIGURED" : "history.attachment.state.AVAILABLE";

const FileState = ({ state }: { state: string }) => <Status tone={state === "UNAVAILABLE" ? "bad" : state === "NOT_CONFIGURED" ? "warn" : "good"}>{t(stateKey(state))}</Status>;

/** One file: its facts, what can be done with it, and its preview when `preview` is asked for. */
function OneFile({ attachment, file, preview }: { attachment: Panel; file: FilePanel; preview: boolean }) {
  const base = attachmentBase(attachment.id);
  return (
    <div className="space-y-4">
      <FileLine file={file} uploadedBy={attachment.uploadedBy} uploadedAt={attachment.uploadedAt} />
      <FileProblem state={file.state} />
      {downloadable(file) && (
        <div className="flex flex-wrap gap-2">
          <ButtonLink href={`${base}/view?seq=${file.seq}`} icon={<Eye />}>
            {t("attachment.view")}
          </ButtonLink>
          <ButtonLink plain download href={`${base}/download?seq=${file.seq}`} icon={<Download />}>
            {t("history.attachment.download")}
          </ButtonLink>
        </div>
      )}
      {preview && (
        <>
          {file.state === "TEXT" && (
            <section className="space-y-2">
              <h3 className="font-medium">{t("history.attachment.text")}</h3>
              <NumberedText text={file.text} label={file.fileName} />
              {file.truncated && <p className="text-sm text-muted">{t("history.attachment.truncated")}</p>}
            </section>
          )}
          <section className="space-y-2">
            <h3 className="font-medium">{t("history.attachment.sha256")}</h3>
            <CopyText text={file.sha256} label={t("history.attachment.copySha256", file.fileName)} />
          </section>
        </>
      )}
    </div>
  );
}

/** The files of one attachment: one file as it is, several as a list whose rows open them. */
export function AttachmentPanel({ attachment, preview }: { attachment: Panel; preview: boolean }) {
  const { Records } = useKit();
  const [opened, setOpened] = useState<number | null>(null);
  const base = attachmentBase(attachment.id);
  const [first, second] = attachment.files;
  if (attachment.state === "NOT_FOUND") return <p className="text-muted">{t("history.attachment.notFound")}</p>;
  if (!first) return <FileProblem state={attachment.state} />;
  if (!second) {
    return (
      <div className="space-y-2">
        <h3 className="font-medium break-all">{first.fileName}</h3>
        <OneFile attachment={attachment} file={first} preview={preview} />
      </div>
    );
  }
  const file = attachment.files.find((one) => one.seq === opened);
  return (
    <div className="space-y-3">
      {/* a problem that several files have is told once, above the list */}
      {[...new Set(attachment.files.map((one) => one.state))].map((state) => (
        <FileProblem key={state} state={state} />
      ))}
      <Records
        name="attachment-files"
        label={t("deliverable.attachment")}
        rows={attachment.files}
        rowKey={(one) => one.seq}
        onOpen={(one) => setOpened(one.seq)}
        columns={[
          { key: "name", header: t("attachment.col.name"), main: true, cell: (one) => one.fileName },
          { key: "type", header: t("attachment.col.type"), desktopOnly: true, cell: (one) => one.mediaType },
          { key: "size", header: t("attachment.col.size"), align: "end", cell: (one) => bytes(one.sizeBytes) },
          { key: "state", header: t("common.status"), cell: (one) => <FileState state={one.state} /> },
        ]}
        item={(one) => ({ title: one.fileName, status: <FileState state={one.state} />, facts: [bytes(one.sizeBytes), one.mediaType] })}
        actions={(one) => [downloadable(one) && { label: `${t("history.attachment.download")}: ${one.fileName}`, icon: <Download />, href: `${base}/download?seq=${one.seq}`, plain: true }]}
        empty={<None />}
      />
      <Dialog open={file !== undefined} onClose={() => setOpened(null)} title={file?.fileName ?? ""} wide>
        {file && <OneFile attachment={attachment} file={file} preview={preview} />}
      </Dialog>
    </div>
  );
}
