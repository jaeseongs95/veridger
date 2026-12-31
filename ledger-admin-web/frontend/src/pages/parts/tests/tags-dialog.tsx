// SPDX-License-Identifier: AGPL-3.0-or-later
// The tags of a project: make one, rename one, retire one or bring it back.
import { Plus } from "lucide-react";
import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { postOnce } from "@/lib/requests";
import type { Flash, Refusal } from "@/lib/types";
import { NoMatch } from "@/records/list";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Dialog } from "@/ui/dialog";
import { FooterPlace } from "@/ui/dialog-footer";
import type { DialogState } from "@/ui/dialog-state";
import { Field, Input } from "@/ui/field";
import { takeFocus } from "@/ui/focus";
import { Form, LeaveButton, usePageForm } from "@/ui/form";
import { useLeaveGuard } from "@/ui/leave-guard";
import { useFew } from "@/ui/more";
import { Badge, Notice } from "@/ui/status";
import { Code } from "@/ui/text";

interface Tag {
  code: string;
  name: string;
  state: string;
  version: number;
  renameOperationKey: string;
  stateOperationKey: string;
}

interface Props extends Refusal, Flash {
  choice: { selected: string | null };
  tags: Tag[];
  newTag: { code: string | null; name: string | null; operationKey: string; failed: boolean; codeTaken: boolean; nameTaken: boolean };
  renameTag: { code: string | null; name: string | null; operationKey: string; nameTaken: boolean } | null;
  listHref: string;
  dialogRefused?: boolean;
}

/** The tags of one page of the dialog. */
const PAGE_TAGS = 25;

function NewTag({
  onCancel,
  onSaved,
  focus,
}: {
  /** Closes the form; without it, Cancel closes the dialog. */ onCancel?: () => void;
  onSaved: () => void;
  focus: boolean;
}) {
  const page = useProps<Props>();
  const { newTag, choice, listHref, fieldErrors } = page;
  const form = usePageForm(
    "/tests/tags",
    { code: newTag.code ?? "", name: newTag.name ?? "" },
    { onSaved, hidden: { project: choice.selected, operationKey: newTag.operationKey, returnTo: listHref }, quiet: true },
  );
  const taken = page.formErrorCode === "DUPLICATE_KEY";
  const wrong = (field: "code" | "name") =>
    !newTag.failed
      ? undefined
      : taken && newTag[`${field}Taken`]
        ? t(field === "code" ? "tests.tags.codeTaken" : "tests.tags.nameTaken")
        : fieldErrors?.[field];
  return (
    <Form form={form} save={t("tests.tags.add")} extra={onCancel && <LeaveButton then={onCancel} />}>
      <Field label={t("tests.tags.code")} hint={t("tests.tags.codeHelp")} error={wrong("code")}>
        {(control) => (
          <Input
            {...control}
            {...form.bind("code")}
            ref={focus ? takeFocus : undefined}
            required
            maxLength={32}
            pattern="[A-Z][A-Z0-9_]{0,31}"
            autoCapitalize="characters"
            spellCheck={false}
          />
        )}
      </Field>
      <Field label={t("tests.tags.name")} hint={t("tests.tags.nameHelp")} error={wrong("name")}>
        {(control) => <Input {...control} {...form.bind("name")} required maxLength={200} />}
      </Field>
    </Form>
  );
}

/** The form of a new tag behind its button, so that the tags themselves have the room; a project without a tag starts with it. */
function AddTag() {
  const { newTag, tags } = useProps<Props>();
  const [open, setOpen] = useState(() => tags.length === 0 || newTag.failed);
  const [asked, setAsked] = useState(false);
  // only a tag that was added empties the form: every page brings a new operation key, also after another tag was changed
  const [added, setAdded] = useState(0);
  if (!open) {
    return (
      <Button
        icon={<Plus />}
        onClick={() => {
          setAsked(true);
          setOpen(true);
        }}
      >
        {t("tests.tags.add")}
      </Button>
    );
  }
  return (
    <NewTag
      key={added}
      focus={asked}
      onSaved={() => setAdded((before) => before + 1)}
      onCancel={tags.length > 0 ? () => setOpen(false) : undefined}
    />
  );
}

/** `replaced`: what another renaming would take away is told there, as every form tells its dialog. */
function Rename({ tag, onDone, replaced }: { tag: Tag; onDone: () => void; replaced: DialogState["forms"] }) {
  const page = useProps<Props>();
  const { renameTag, choice, listHref, fieldErrors } = page;
  const refused = renameTag?.code === tag.code ? renameTag : null;
  const form = usePageForm(
    "/tests/tags/rename",
    { name: refused?.name ?? tag.name },
    {
      onSaved: onDone,
      quiet: true,
      hidden: {
        project: choice.selected,
        code: tag.code,
        expectedVersion: tag.version,
        operationKey: refused?.operationKey ?? tag.renameOperationKey,
        returnTo: listHref,
      },
    },
  );
  const error = !refused
    ? undefined
    : page.formErrorCode === "DUPLICATE_KEY" && refused.nameTaken
      ? t("tests.tags.nameTaken")
      : fieldErrors?.name;
  const changed = form.changed || !!form.refusal;
  useLayoutEffect(() => {
    replaced.set(tag.code, { changed, busy: form.busy });
    return () => {
      replaced.delete(tag.code);
    };
  }, [replaced, tag.code, changed, form.busy]);
  return (
    <Form form={form} save={t("common.save")} extra={<LeaveButton then={onDone} />} className="basis-full max-w-none">
      <Field label={t("tests.tags.name")} error={error}>
        {(control) => <Input {...control} {...form.bind("name")} ref={takeFocus} required maxLength={200} />}
      </Field>
    </Form>
  );
}

interface RowProps {
  tag: Tag;
  hidden: boolean;
  renaming: boolean;
  /** Renames this row instead of the one that is being renamed. */
  onRename: () => void;
  onRenamed: () => void;
  replaced: DialogState["forms"];
}

function TagRow({ tag, hidden, renaming, onRename, onRenamed, replaced }: RowProps) {
  const { choice, listHref } = useProps<Props>();
  const active = tag.state === "ACTIVE";
  const [asking, setAsking] = useState(false);
  const change = () => {
    setAsking(false);
    postOnce(
      "/tests/tags/state",
      {
        project: choice.selected ?? "",
        code: tag.code,
        state: active ? "RETIRED" : "ACTIVE",
        expectedVersion: String(tag.version),
        operationKey: tag.stateOperationKey,
        returnTo: listHref,
      },
      { preserveScroll: true, preserveState: true },
    );
  };
  // the button of the renaming left the row with its form: the focus goes back to it, unless another row took it
  const renameButton = useRef<HTMLButtonElement>(null);
  const wasRenaming = useRef(renaming);
  useEffect(() => {
    if (wasRenaming.current && !renaming && document.activeElement === document.body) renameButton.current?.focus();
    wasRenaming.current = renaming;
  }, [renaming]);
  return (
    <li className={cx("flex flex-wrap items-center gap-x-3 gap-y-2 px-3 py-2", hidden && "hidden")}>
      {/* while the name is changed, its input stands for it: the old name and the other buttons would say the same twice */}
      <span className="min-w-20 flex-1">
        {!renaming && (
          <span className="line-clamp-2 font-medium wrap-anywhere" title={tag.name}>
            {tag.name}
          </span>
        )}
        <span className="flex flex-wrap items-center gap-x-2">
          <Code className="text-muted">{tag.code}</Code>
          {!renaming && <Badge tone={active ? "good" : "neutral"}>{label("testTagState", tag.state)}</Badge>}
        </span>
      </span>
      {!renaming && (
        <span className="ml-auto flex shrink-0 gap-2">
          <Button ref={renameButton} aria-label={`${t("tests.tags.rename")}: ${tag.name}`} onClick={onRename}>
            {t("tests.tags.rename")}
          </Button>
          <Button
            aria-label={`${t(active ? "tests.tags.retire" : "tests.tags.restore")}: ${tag.name}`}
            onClick={() => (active ? setAsking(true) : change())}
          >
            {t(active ? "tests.tags.retire" : "tests.tags.restore")}
          </Button>
        </span>
      )}
      {asking && active && !renaming && (
        // asked in the row, because a dialog over a dialog hides what is asked about
        <div className="basis-full">
          <Notice tone="warn" live title={t("tests.tags.retireConfirm", tag.name)}>
            <p className="mb-2">{t("tests.tags.retireConfirm.body")}</p>
            <div className="flex flex-wrap justify-end gap-2">
              <Button onClick={() => setAsking(false)}>{t("common.cancel")}</Button>
              <Button look="danger" onClick={change}>
                {t("tests.tags.retire")}
              </Button>
            </div>
          </Notice>
        </div>
      )}
      {renaming && <Rename tag={tag} onDone={onRenamed} replaced={replaced} />}
    </li>
  );
}

/** Many tags are found by their name or code and are read a page at a time; one tag at a time is renamed, and it stays in sight. */
function TagList({ tags }: { tags: Tag[] }) {
  const { renameTag } = useProps<Props>();
  const [renaming, setRenaming] = useState<string | null>(renameTag?.code ?? null);
  const [search, setSearch] = useState("");
  // a syllable that is being composed does not narrow the list yet
  const [composing, setComposing] = useState<string | null>(null);
  const wanted = (composing ?? search).trim().toLowerCase();
  const matching = tags.filter((tag) => `${tag.name} ${tag.code}`.toLowerCase().includes(wanted));
  const page = useFew(matching, PAGE_TAGS);
  const shown = new Set(page.shown.map((tag) => tag.code));
  // one name is changed at a time: taking the input of another row away asks first
  const { guard, question } = useLeaveGuard(() => setRenaming(null));
  return (
    <>
      {tags.length > 10 && (
        <Input
          aria-label={t("tests.cases.tagsSearch")}
          placeholder={t("tests.cases.tagsSearch")}
          value={search}
          maxLength={200}
          onChange={(event) => setSearch(event.target.value)}
          onCompositionStart={() => setComposing(search)}
          onCompositionEnd={() => setComposing(null)}
        />
      )}
      {/* a row that is not shown is hidden, not removed, so that what was typed to rename it is kept */}
      <ul className="divide-y rounded-lg border">
        {tags.map((tag) => (
          <TagRow
            key={tag.code}
            tag={tag}
            hidden={!shown.has(tag.code) && renaming !== tag.code}
            renaming={renaming === tag.code}
            onRename={() => guard.leave(() => setRenaming(tag.code))}
            onRenamed={() => setRenaming(null)}
            replaced={guard.forms}
          />
        ))}
      </ul>
      {question}
      {matching.length === 0 && (
        <NoMatch
          onReset={() => {
            setSearch("");
            setComposing(null);
          }}
        />
      )}
      {page.more}
    </>
  );
}

export function TagsDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  const page = useProps<Props>();
  return (
    <Dialog open={open} onClose={onClose} title={t("tests.tags.title")} description={t("tests.tags.intro")}>
      {/* several small forms: each keeps its buttons under its own fields, none of them is the task of the dialog */}
      <FooterPlace value={false}>
        <div className="space-y-4">
          {page.dialogRefused && page.formErrorDetail && (
            <Notice tone="bad" alert actions={page.formOutdated && <Button onClick={() => location.reload()}>{t("ui.reload")}</Button>}>
              {page.formErrorDetail}
            </Notice>
          )}
          {page.flashKey && (
            <output className="block rounded-md bg-good-soft px-4 py-3 text-good">
              {t(page.flashKey, ...(page.flashArgs ?? []))}
            </output>
          )}
          <AddTag />
          <section aria-label={t("tests.tags.list")} className="space-y-2">
            <h3 className="font-semibold">{t("tests.tags.list")}</h3>
            {page.tags.length === 0 && <p className="text-sm text-muted">{t("tests.tags.empty")}</p>}
            {page.tags.length > 0 && <TagList tags={page.tags} />}
          </section>
        </div>
      </FooterPlace>
    </Dialog>
  );
}
