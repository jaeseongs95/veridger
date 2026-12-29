// SPDX-License-Identifier: AGPL-3.0-or-later
// The place of new uploads and the size limit of their file list.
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

const Result = ({ saved, text }: { saved: boolean; text: string }) => (
  <Notice tone={saved ? "good" : "warn"} alert={!saved}>
    {text}
  </Notice>
);

function SelectStorage({ page }: { page: Settings }) {
  const paths = page.storagePaths ?? [];
  const form = usePageForm("/attachments/storage", { directory: page.storageRejectedPath ?? page.storagePath ?? "" }, { hidden: { shown: page.rejectedStorageShown ?? page.storageShown ?? "" } });
  return (
    <Form form={form} save={t("attachments.storage.save")} look="secondary">
      <Field label={t("attachments.storage.path")} hint={t("attachments.storage.help")} error={form.error("directory")}>
        {(control) => (
          <Select {...control} {...form.bind("directory")} required options={paths.map((path) => ({ value: path, label: path === page.storagePath ? t("attachments.storage.current", path) : path }))} />
        )}
      </Field>
      <Code className="break-all">{form.data.directory}</Code>
    </Form>
  );
}

function CreateStorage({ page }: { page: Settings }) {
  const form = usePageForm("/attachments/storage/new", { name: page.storageRejectedName ?? "" }, { hidden: { shown: page.rejectedStorageShown ?? page.storageShown ?? "" } });
  return (
    <Form form={form} save={t("attachments.storage.new.save")} look="secondary">
      <Field label={t("attachments.storage.new.label")} hint={`${t("attachments.storage.new.rule")} ${t("attachments.storage.new.help")}`} error={form.error("name")}>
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
  const message = page.storageMessage ? <Result saved={page.storageSaved === true} text={t(page.storageMessage)} /> : null;
  const choice = (page.storagePaths ?? []).some((path) => path !== page.storagePath);
  const created = page.storageForm === "create";
  return (
    <Section title={t("attachments.storage.title")} description={t("attachments.storage.result")}>
      {/* the answer to a choice stays when nothing is left to choose */}
      {!choice && !created && message}
      <div className={cx("grid gap-4", choice && "xl:grid-cols-2")}>
        {choice && (
          <Card className="space-y-4">
            <h3 className="font-semibold">{t("attachments.storage.select.title")}</h3>
            {!created && message}
            {/* a new place in use starts the forms again */}
            <SelectStorage key={page.storagePath} page={page} />
          </Card>
        )}
        <Card className="space-y-4">
          <h3 className="font-semibold">{t("attachments.storage.new.title")}</h3>
          {created && message}
          <CreateStorage key={page.storagePath} page={page} />
        </Card>
      </div>
    </Section>
  );
}

function LimitForm({ page }: { page: Settings }) {
  const form = usePageForm(
    "/attachments/upload-limit",
    { manifestLimit: String(page.rejectedManifestLimit ?? page.manifestLimit ?? "") },
    { hidden: { shown: page.rejectedLimitShown ?? page.limitShown ?? "" } },
  );
  const range = t("attachments.limit.range", page.minManifestLimit, page.maxManifestLimit);
  return (
    <Form form={form} save={t("attachments.limit.save")} look="secondary">
      <Field label={t("attachments.limit.manifest")} hint={`${range} ${t("attachments.limit.help")}`} error={form.error("manifestLimit")}>
        {(control) => (
          <Input {...control} {...form.bind("manifestLimit")} type="number" required step={1} inputMode="numeric" min={page.minManifestLimit ?? undefined} max={page.maxManifestLimit ?? undefined} />
        )}
      </Field>
    </Form>
  );
}

export function LimitSection() {
  const page = useProps<Settings>();
  const saved = page.uploadLimitSaved;
  return (
    <Section title={t("attachments.limit.title")}>
      <Card className="space-y-4">
        {saved !== null && saved !== undefined && <Result saved={saved} text={t(saved ? "attachments.limit.saved" : "attachments.limit.invalid")} />}
        <LimitForm key={page.manifestLimit} page={page} />
      </Card>
    </Section>
  );
}
