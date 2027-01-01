// SPDX-License-Identifier: AGPL-3.0-or-later
import { Download } from "lucide-react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Disclosure } from "@/ui/layout";
import { Markdown } from "@/ui/markdown";
import { TextBox } from "@/ui/more";
import { attachmentBase, downloadable, type FilePanel, FileLine, FileProblem, type Panel } from "../parts/records/attachment";
import { NumberedText } from "../parts/records/numbered-text";

const isMarkdown = (file: FilePanel) => file.state === "TEXT" && (file.mediaType.split(";", 1)[0]!.trim() === "text/markdown" || /\.(md|markdown)$/i.test(file.fileName));

/** The headings of a file stand apart in size, as they do where it was written; the page demotes them below its own title. */
const HEADINGS = "[&_h2]:text-xl [&_h3]:text-lg [&_h4]:text-md";

function Content({ id, file }: { id: string; file: FilePanel }) {
  const { sheet } = useKit();
  if (file.state === "IMAGE") {
    return <img src={`${attachmentBase(id)}/image?seq=${file.seq}`} alt={file.fileName} className="max-w-full rounded-md border" />;
  }
  if (isMarkdown(file)) {
    return (
      <>
        <TextBox label={file.fileName}>
          <Markdown text={file.text} under={1} className={HEADINGS} />
        </TextBox>
        {/* the text above holds the same words, so the source, which can be very long, waits until it is asked for */}
        <Disclosure later title={t("attachment.viewer.source")}>
          <NumberedText text={file.text} label={t("attachment.viewer.source")} wrapped={sheet} find />
        </Disclosure>
      </>
    );
  }
  if (file.state === "TEXT") return <NumberedText text={file.text} label={file.fileName} wrapped={sheet} find />;
  if (file.state === "DOWNLOAD") return <p className="text-muted">{t("attachment.viewer.none")}</p>;
  return <FileProblem state={file.state} />;
}

export default function AttachmentViewerPage() {
  const { attachment } = useProps<{ attachment: Panel }>();
  const { Page } = useKit();
  const file = attachment.files[0];
  return (
    <Page
      title={file?.fileName ?? t("attachment.view")}
      back={{ href: `${attachmentBase(attachment.id)}/details`, label: t("history.attachment.details") }}
      primary={
        file && downloadable(file)
          ? { label: t("history.attachment.download"), icon: <Download />, href: `${attachmentBase(attachment.id)}/download?seq=${file.seq}`, plain: true }
          : undefined
      }
    >
      {file ? (
        <div className="space-y-4">
          <FileLine file={file} uploadedBy={attachment.uploadedBy} uploadedAt={attachment.uploadedAt} />
          {file.truncated && <p className="text-sm text-muted">{t("history.attachment.truncated")}</p>}
          <Content id={attachment.id} file={file} />
        </div>
      ) : (
        <p className="text-muted">{t("history.attachment.notFound")}</p>
      )}
    </Page>
  );
}
