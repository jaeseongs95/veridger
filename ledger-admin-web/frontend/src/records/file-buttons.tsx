// SPDX-License-Identifier: AGPL-3.0-or-later
import { Download, Eye } from "lucide-react";
import type { Column } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { ButtonLink } from "@/ui/button";
import type { Action } from "@/ui/menu";
import { None } from "@/ui/text";
import type { AttachedFile } from "./item/types";

interface Files {
  view: string;
  download: string;
  /** The address is the file itself, not the page that lists the files. */
  direct: boolean;
}

/** Where the files of an attachment are seen and taken: a single file itself, else the page of all of them. */
function filesOf(attachmentId: string, files: AttachedFile[] | undefined): Files {
  const base = `/attachments/${encodeURIComponent(attachmentId)}`;
  const [only, second] = files ?? [];
  return only && !second
    ? { view: `${base}/view?seq=${only.seq}`, download: `${base}/download?seq=${only.seq}`, direct: true }
    : { view: `${base}/details`, download: `${base}/details?preview=false`, direct: false };
}

/** The column and, for a phone, the actions that open and download what is attached to a row. */
export function useFileButtons<T extends { attachmentId: string | null }>(name: (row: T) => string): { column: Column<T>; actions: (row: T) => Action[] } {
  const { attachedFiles } = useProps<{ attachedFiles?: Record<string, AttachedFile[]> }>();
  const of = (row: T) => (row.attachmentId ? filesOf(row.attachmentId, attachedFiles?.[row.attachmentId]) : null);
  return {
    column: {
      key: "files",
      header: t("deliverables.attachment"),
      essential: true,
      cell: (row) => {
        const files = of(row);
        if (!files) return <None />;
        return (
          <span className="-my-1 inline-flex">
            <ButtonLink look="ghost" href={files.view} label={`${t("attachment.view")}: ${name(row)}`} icon={<Eye />} />
            <ButtonLink look="ghost" plain={files.direct} download={files.direct} href={files.download} label={`${t("history.attachment.download")}: ${name(row)}`} icon={<Download />} />
          </span>
        );
      },
    },
    actions: (row) => {
      const files = of(row);
      return files
        ? [
            { label: t("attachment.view"), icon: <Eye />, href: files.view },
            { label: t("history.attachment.download"), icon: <Download />, href: files.download, plain: files.direct },
          ]
        : [];
    },
  };
}
