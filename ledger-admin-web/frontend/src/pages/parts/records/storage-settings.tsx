// SPDX-License-Identifier: AGPL-3.0-or-later
// The place of new uploads and the size limit of their file list.
import { type ReactNode, useEffect, useRef } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Field, Input, Select } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { cx } from "@/ui/cx";
import { Card, Section } from "@/ui/layout";
import { Notice } from "@/ui/status";
import { Code } from "@/ui/text";

export interface Settings {
  storagePath?: string | null;
  storageShown?: string | null;
  storagePaths?: string[];
  locationsPrefix?: string | null;
  manifestLimit?: number | null;
  limitShown?: string | null;
  minManifestLimit?: number | null;
  maxManifestLimit?: number | null;
  storageMessage?: string | null;
  storageSaved?: boolean | null;
  storageForm?: string | null;
  storageRejectedPath?: string | null;
  storageRejectedName?: string | null;
  rejectedStorageShown?: string | null;
  uploadLimitSaved?: boolean | null;
  rejectedManifestLimit?: number | null;
  rejectedLimitShown?: string | null;
}

/** What the last save of a form of this page came to; the focus goes to it, or to the input that was refused. */
function Answer({ saved, text, children }: { saved: boolean | null | undefined; text: string; children: ReactNode }) {
  const page = useProps();
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (typeof saved === "boolean") box.current?.querySelector<HTMLElement>(saved ? '[role="status"]' : '[aria-invalid="true"]')?.focus();
  }, [page, saved]);
  return (
    <div ref={box} className="space-y-4">
      {saved && (
        <div role="status" tabIndex={-1} className="outline-none">
          <Notice tone="good">{text}</Notice>
        </div>
      )}
      {children}
    </div>
  );
}

/** Why the place that the form named was not taken. */
const refusal = (page: Settings, form: string) => (page.storageMessage && page.storageSaved !== true && page.storageForm === form ? t(page.storageMessage) : undefined);

function SelectStorage({ page }: { page: Settings }) {
  const paths = page.storagePaths ?? [];
  const chosen = (from: Settings) => ({ directory: from.storageRejectedPath ?? from.storagePath ?? "" });
  const form = usePageForm("/attachments/storage", chosen(page), {
    hidden: { shown: page.rejectedStorageShown ?? page.storageShown ?? "" },
    onSaved: (next) => {
      form.setAll(chosen(next as Settings));
    },
  });
  return (
    <Form form={form} save={t("attachments.storage.save")} look="secondary">
      <Field label={t("attachments.storage.path")} hint={t("attachments.storage.help")} error={form.error("directory") ?? refusal(page, "select")}>
        {(control) => (
          <Select {...control} {...form.bind("directory")} required options={paths.map((path) => ({ value: path, label: path === page.storagePath ? t("attachments.storage.current", path) : path }))} />
        )}
      </Field>
      <Code className="break-all">{form.data.directory}</Code>
    </Form>
  );
}

function CreateStorage({ page }: { page: Settings }) {
  const typed = (from: Settings) => ({ name: from.storageRejectedName ?? "" });
  const form = usePageForm("/attachments/storage/new", typed(page), {
    hidden: { shown: page.rejectedStorageShown ?? page.storageShown ?? "" },
    onSaved: (next) => {
      form.setAll(typed(next as Settings));
    },
  });
  return (
    <Form form={form} save={t("attachments.storage.new.save")} look="secondary">
      <Field label={t("attachments.storage.new.label")} hint={`${t("attachments.storage.new.rule")} ${t("attachments.storage.new.help")}`} error={form.error("name") ?? refusal(page, "create")}>
        {(control) => (
          <div className="grid gap-1">
            <Code className="break-all text-muted">{page.locationsPrefix}</Code>
            <Input {...control} {...form.bind("name")} required maxLength={63} spellCheck={false} autoCapitalize="off" pattern="[a-z0-9][a-z0-9_\-]{0,62}" />
          </div>
        )}
      </Field>
    </Form>
  );
}

export function StorageSection() {
  const page = useProps<Settings>();
  const choice = (page.storagePaths ?? []).some((path) => path !== page.storagePath);
  const created = page.storageForm === "create";
  const answer = { saved: page.storageMessage ? page.storageSaved === true : null, text: page.storageMessage ? t(page.storageMessage) : "" };
  return (
    <Section title={t("attachments.storage.title")} description={t("attachments.storage.result")}>
      {/* the answer to a choice stays when nothing is left to choose */}
      {!choice && !created && answer.saved !== null && (answer.saved ? <Answer {...answer}>{null}</Answer> : <Notice tone="warn" alert>{answer.text}</Notice>)}
      <div className={cx("grid gap-4", choice && "xl:grid-cols-2")}>
        {choice && (
          <Card className="space-y-4">
            <h3 className="font-semibold">{t("attachments.storage.select.title")}</h3>
            <Answer {...answer} saved={created ? null : answer.saved}>
              <SelectStorage page={page} />
            </Answer>
          </Card>
        )}
        <Card className="space-y-4">
          <h3 className="font-semibold">{t("attachments.storage.new.title")}</h3>
          <Answer {...answer} saved={created ? answer.saved : null}>
            <CreateStorage page={page} />
          </Answer>
        </Card>
      </div>
    </Section>
  );
}

function LimitForm({ page }: { page: Settings }) {
  const typed = (from: Settings) => ({ manifestLimit: String(from.rejectedManifestLimit ?? from.manifestLimit ?? "") });
  const form = usePageForm("/attachments/upload-limit", typed(page), {
    hidden: { shown: page.rejectedLimitShown ?? page.limitShown ?? "" },
    onSaved: (next) => {
      form.setAll(typed(next as Settings));
    },
  });
  const range = t("attachments.limit.range", page.minManifestLimit, page.maxManifestLimit);
  return (
    <Form form={form} save={t("attachments.limit.save")} look="secondary">
      <Field label={t("attachments.limit.manifest")} hint={`${range} ${t("attachments.limit.help")}`} error={form.error("manifestLimit") ?? (page.uploadLimitSaved === false ? t("attachments.limit.invalid") : undefined)}>
        {(control) => (
          <Input {...control} {...form.bind("manifestLimit")} type="number" required step={1} inputMode="numeric" min={page.minManifestLimit ?? undefined} max={page.maxManifestLimit ?? undefined} />
        )}
      </Field>
    </Form>
  );
}

export function LimitSection() {
  const page = useProps<Settings>();
  return (
    <Section title={t("attachments.limit.title")}>
      <Card className="space-y-4">
        <Answer saved={page.uploadLimitSaved} text={t("attachments.limit.saved")}>
          <LimitForm page={page} />
        </Answer>
      </Card>
    </Section>
  );
}
