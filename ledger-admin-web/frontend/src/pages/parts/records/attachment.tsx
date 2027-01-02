// SPDX-License-Identifier: AGPL-3.0-or-later
import { usePage } from "@inertiajs/react";
import { Download, Eye } from "lucide-react";
import { type ReactNode, useEffect, useRef, useState } from "react";
import { useKit } from "@/devices/kit";
import { ask } from "@/lib/ask";
import { SearchBox } from "@/records/controls";
import { t } from "@/lib/i18n";
import { bytes } from "@/lib/format";
import { useLate } from "@/lib/late";
import { useNames } from "@/lib/labels";
import { FileGrid, shortName, typeName } from "@/records/files";
import { NoMatch } from "@/records/list";
import { Button, ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Select } from "@/ui/field";
import { Disclosure } from "@/ui/layout";
import { Notice, Status } from "@/ui/status";
import { Code, CopyButton, CopyText, Time } from "@/ui/text";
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
      {typeName(file.mediaType)} · {bytes(file.sizeBytes)} · {names.session(uploadedBy, uploadedAt)} · <Time at={uploadedAt} />
    </p>
  );
}

const stateKey = (state: string) =>
  state === "UNAVAILABLE" ? "history.attachment.state.UNAVAILABLE" : state === "NOT_CONFIGURED" ? "history.attachment.state.NOT_CONFIGURED" : "history.attachment.state.AVAILABLE";

const FileState = ({ state }: { state: string }) => <Status tone={state === "UNAVAILABLE" ? "bad" : state === "NOT_CONFIGURED" ? "warn" : "good"}>{t(stateKey(state))}</Status>;

interface OneFileProps {
  attachment: Panel;
  file: FilePanel;
  preview: boolean;
  popup?: boolean;
  /** What stands in the place of a text that is not here yet. */
  pending?: ReactNode;
}

/** One file: its facts, what can be done with it, and its preview when `preview` is asked for. `popup`: it is shown in one. */
function OneFile({ attachment, file, preview, popup, pending }: OneFileProps) {
  // a phone has no room for a long line, so the text opens wrapped there
  const { sheet } = useKit();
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
          {/* the hash is for checking a downloaded file, which few readers do; above the text, so what it opens is in sight */}
          <Disclosure title={t("history.attachment.sha256")}>
            <CopyText text={file.sha256} label={t("history.attachment.copySha256", file.fileName)} />
          </Disclosure>
          {pending ?? (file.state === "TEXT" && (
            <section className="space-y-2">
              <h3 className="font-medium">{t("history.attachment.text")}</h3>
              <NumberedText text={file.text} label={file.fileName} wrapped={sheet} short={popup} />
              {file.truncated && <p className="text-sm text-muted">{t("history.attachment.truncated")}</p>}
            </section>
          ))}
        </>
      )}
    </div>
  );
}

/** The file as the page of its viewer tells it, or that the sign-in has ended; any other answer is a failure. */
async function fileAt(address: string, version: string | null, signal: AbortSignal): Promise<FilePanel | "signedOut"> {
  const headers: Record<string, string> = { Accept: "application/json", "X-Inertia": "true" };
  if (version) headers["X-Inertia-Version"] = version;
  const response = await ask(address, { cache: "no-store", headers, signal });
  if (response.status === 401 || (response.redirected && new URL(response.url).pathname === "/login")) return "signedOut";
  // the server has another build of the pages
  if (response.status === 409) location.reload();
  if (!response.ok) throw new Error(`the file was answered with ${response.status}`);
  const page = (await response.json()) as { props: { attachment: Panel } };
  const file = page.props.attachment.files[0];
  if (!file) throw new Error("the answer holds no file");
  return file;
}

/** The texts that were read, by the SHA-256 of their file, which fixes the content. */
type Texts = Map<string, Pick<FilePanel, "text" | "truncated">>;

/**
 * A file opened from the list. The list carries no text, so the text is read now and kept in `texts` for its next opening; closing
 * the file gives up the reading.
 */
function OpenedFile({ attachment, file, preview, texts }: { attachment: Panel; file: FilePanel; preview: boolean; texts: Texts }) {
  const { version } = usePage();
  const unread = preview && file.state === "TEXT" && !file.text && file.sizeBytes > 0;
  const [read, setRead] = useState<FilePanel | "failed" | "signedOut" | null>(() => {
    const kept = unread ? texts.get(file.sha256) : undefined;
    return kept ? { ...file, ...kept } : null;
  });
  const [attempt, setAttempt] = useState(0);
  const late = useLate(unread && read === null);
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (!unread || read !== null) return undefined;
    const request = new AbortController();
    fileAt(`${attachmentBase(attachment.id)}/view?seq=${file.seq}`, version, request.signal).then(
      (answered) => {
        if (request.signal.aborted) return;
        if (answered !== "signedOut" && answered.state === "TEXT" && answered.sha256 === file.sha256) texts.set(file.sha256, { text: answered.text, truncated: answered.truncated });
        setRead(answered);
      },
      (failure: unknown) => {
        if (request.signal.aborted) return;
        console.error("the text of the file could not be read", failure);
        setRead("failed");
      },
    );
    return () => request.abort();
  }, [attempt]);
  const answered = typeof read === "object" && read !== null ? read : null;
  const retry = () => {
    // the button goes with the failure, so the focus goes to what it was in
    box.current?.focus();
    setRead(null);
    setAttempt(attempt + 1);
  };
  const pending = unread && !answered && (
    <div className="space-y-2">
      <output className="block text-sm text-muted">
        {late ? t("history.attachment.loading") : read === "failed" ? t("history.attachment.loadFailed") : ""}
      </output>
      {read === "failed" && <Button onClick={retry}>{t("error.page.retry")}</Button>}
      {read === "signedOut" && (
        <Notice tone="bad" alert>
          {t("navigation.sessionExpired")}
        </Notice>
      )}
    </div>
  );
  return (
    <div ref={box} tabIndex={-1}>
      <OneFile attachment={attachment} file={answered ?? file} preview={preview} popup pending={pending || undefined} />
    </div>
  );
}

const CHECK = "ledger-server-tool attachments-check";

/** How many files are missing or damaged, told once, with the command that checks them for those who run the server. */
function Damaged({ files }: { files: FilePanel[] }) {
  const lost = files.filter((file) => file.state === "UNAVAILABLE").length;
  if (lost === 0) return null;
  return (
    <div className="space-y-2">
      <Notice tone="bad">{t("attachment.files.damaged", lost, files.length)}</Notice>
      <Disclosure title={t("attachment.files.howToCheck")}>
        <p className="flex flex-wrap items-center gap-x-2">
          <Code className="break-words">{CHECK}</Code>
          <CopyButton text={CHECK} />
        </p>
      </Disclosure>
    </div>
  );
}

const ORDERS: Record<string, (a: FilePanel, b: FilePanel) => number> = {
  order: (a, b) => a.seq - b.seq,
  name: (a, b) => a.fileName.localeCompare(b.fileName),
  size: (a, b) => b.sizeBytes - a.sizeBytes,
};

/** Narrows and orders the files of a long list in the browser, which has them all. */
function useFound(files: FilePanel[]) {
  const [text, setText] = useState("");
  const [state, setState] = useState("");
  const [order, setOrder] = useState("order");
  const { sheet } = useKit();
  // on a phone the search takes its line and the two choices share the next one
  const choice = sheet ? "min-w-0 flex-1 basis-36" : "w-44";
  const states = [...new Set(files.map((file) => file.state === "UNAVAILABLE" || file.state === "NOT_CONFIGURED" ? file.state : "AVAILABLE"))];
  const found = files
    .filter((file) => file.fileName.toLowerCase().includes(text.toLowerCase()) && (!state || stateKey(file.state) === stateKey(state)))
    .toSorted(ORDERS[order]);
  const controls = files.length > 5 && (
    <div className="flex flex-wrap items-center gap-2">
      <SearchBox live label={t("attachment.files.search")} value={text} onSearch={setText} className={sheet ? "basis-full" : "min-w-48 flex-1 sm:max-w-72"} />
      {states.length > 1 && (
        <Select
          aria-label={t("common.status")}
          className={choice}
          value={state}
          onChange={(event) => setState(event.target.value)}
          options={[{ value: "", label: t("attachment.files.anyState") }, ...states.map((value) => ({ value, label: t(stateKey(value)) }))]}
        />
      )}
      <Select
        aria-label={t("attachment.files.order")}
        className={choice}
        value={order}
        onChange={(event) => setOrder(event.target.value)}
        options={Object.keys(ORDERS).map((value) => ({ value, label: t(`attachment.files.order.${value}`) }))}
      />
    </div>
  );
  const none = (
    <NoMatch
      onReset={() => {
        setText("");
        setState("");
      }}
    />
  );
  return { found, controls, none };
}

/** The files of one attachment: one file as it is, several as a list whose rows open them. */
export function AttachmentPanel({ attachment, preview }: { attachment: Panel; preview: boolean }) {
  const [opened, setOpened] = useState<number | null>(null);
  // in the memory of this page only, so that nothing of a file stays in the browser
  const [texts] = useState<Texts>(() => new Map());
  const { found, controls, none } = useFound(attachment.files);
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
      {attachment.files.some((one) => one.state === "NOT_CONFIGURED") && <FileProblem state="NOT_CONFIGURED" />}
      <Damaged files={attachment.files} />
      {controls}
      <FileGrid
        name="attachment-files"
        label={t("deliverable.attachment")}
        rows={found}
        empty={none}
        base={() => base}
        takes={downloadable}
        state={(one) => <FileState state={one.state} />}
        at={() => attachment.uploadedAt}
        onOpen={(one) => setOpened(one.seq)}
      />
      <Dialog open={file !== undefined} onClose={() => setOpened(null)} title={file ? shortName(file.fileName) : ""} wide>
        {file && (
          <div className="space-y-4">
            {/* the name of the popup is the short one; the whole name is asked for by those who need it */}
            {shortName(file.fileName) !== file.fileName && (
              <Disclosure title={t("attachment.fullName")}>
                <CopyText text={file.fileName} />
              </Disclosure>
            )}
            <OpenedFile key={file.seq} attachment={attachment} file={file} preview={preview} texts={texts} />
          </div>
        )}
      </Dialog>
    </div>
  );
}
