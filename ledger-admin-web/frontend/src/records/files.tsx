// SPDX-License-Identifier: AGPL-3.0-or-later
import { Download, Eye, FileText } from "lucide-react";
import type { ReactNode } from "react";
import { type Column, useKit } from "@/devices/kit";
import { useApp } from "@/lib/app";
import { bytes } from "@/lib/format";
import { t } from "@/lib/i18n";
import { ButtonLink } from "@/ui/button";
import { useFew } from "@/ui/more";
import { None, TextLink, Time } from "@/ui/text";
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

/** A file of a bundle as the server describes it. */
export interface FileFacts {
  seq: number;
  fileName: string;
  mediaType: string;
  sizeBytes: number;
}

/** A media type in words a reader knows; one without such a word stays as it is. */
export function typeName(mediaType: string): string {
  const base = mediaType.split(";", 1)[0]!.trim().toLowerCase();
  if (base === "text/markdown") return "Markdown";
  if (base === "text/plain") return t("attachment.type.text");
  if (base.startsWith("image/")) return t("attachment.type.image", base.slice("image/".length).toUpperCase());
  if (base === "application/json") return "JSON";
  if (base === "application/pdf") return "PDF";
  if (base === "application/zip") return "ZIP";
  return base;
}

/** The longest name that is shown whole, and how much of the end of a longer one always stays. */
const LONG_NAME = 40;
const NAME_END = 16;

/** A long name keeps its beginning and its end: the end is what tells the files of one series apart. */
export function FileName({ name }: { name: string }) {
  if (name.length <= LONG_NAME) return <span className="break-all">{name}</span>;
  return (
    <span className="flex max-w-full min-w-0" title={name}>
      <span className="truncate">{name.slice(0, -NAME_END)}</span>
      <span className="shrink-0">{name.slice(-NAME_END)}</span>
    </span>
  );
}

/** The same shortening for a place that takes a text only. */
export const shortName = (name: string) => (name.length <= LONG_NAME ? name : `${name.slice(0, LONG_NAME - NAME_END)}…${name.slice(-NAME_END)}`);

interface FileGridProps<T> {
  /** The key under which the order and the widths of the columns are remembered. */
  name: string;
  label: string;
  rows: T[];
  /** The address of the bundle that holds a file. */
  base: (file: T) => string;
  /** Whether the file can be viewed and downloaded. */
  takes?: (file: T) => boolean;
  state?: (file: T) => ReactNode;
  /** When the file was recorded, where the server tells it. */
  at?: (file: T) => string | null | undefined;
  /** Opens a popup about the file; without it the name leads to the page that shows the file. */
  onOpen?: (file: T) => void;
}

/** Files as a grid: what each is, and buttons that view and download it. */
export function FileGrid<T extends FileFacts>({ name, label, rows, base, takes = () => true, state, at, onOpen }: FileGridProps<T>) {
  const { Records, sheet } = useKit();
  const view = (file: T) => `${base(file)}/view?seq=${file.seq}`;
  const download = (file: T) => `${base(file)}/download?seq=${file.seq}`;
  const columns: (Column<T> | false)[] = [
    { key: "name", header: t("attachment.col.name"), main: true, cell: (file) => <FileName name={file.fileName} /> },
    { key: "type", header: t("attachment.col.type"), desktopOnly: true, cell: (file) => typeName(file.mediaType) },
    { key: "size", header: t("attachment.col.size"), align: "end", cell: (file) => bytes(file.sizeBytes) },
    !!at && { key: "at", header: t("history.at"), wideOnly: true, cell: (file) => <Time at={at(file)} className="text-muted" /> },
    !!state && { key: "state", header: t("common.status"), cell: state },
    {
      key: "files",
      header: t("deliverables.attachment"),
      cell: (file) =>
        takes(file) ? (
          <span className="-my-1 inline-flex">
            <ButtonLink look="ghost" href={view(file)} label={`${t("attachment.view")}: ${file.fileName}`} icon={<Eye />} />
            <ButtonLink plain download look="ghost" href={download(file)} label={`${t("history.attachment.download")}: ${file.fileName}`} icon={<Download />} />
          </span>
        ) : (
          <None />
        ),
    },
  ];
  return (
    <Records
      name={name}
      label={label}
      rows={rows}
      rowKey={(file) => `${base(file)}:${file.seq}`}
      href={onOpen ? undefined : (file) => (takes(file) ? view(file) : null)}
      onOpen={onOpen}
      columns={columns.filter((column) => !!column)}
      // a phone has no columns: its rows offer the two in a menu; a file that cannot be taken keeps the menu, so all rows look alike
      actions={
        sheet
          ? (file) => {
              const off = !takes(file);
              return [
                { label: `${t("attachment.view")}: ${file.fileName}`, icon: <Eye />, href: off ? undefined : view(file), disabled: off },
                { label: `${t("history.attachment.download")}: ${file.fileName}`, icon: <Download />, href: off ? undefined : download(file), plain: true, disabled: off },
              ];
            }
          : undefined
      }
      item={(file) => ({
        title: <FileName name={file.fileName} />,
        status: state?.(file),
        facts: [typeName(file.mediaType), bytes(file.sizeBytes), at?.(file) ? <Time key="at" at={at(file)} /> : null],
      })}
      empty={<None />}
    />
  );
}
