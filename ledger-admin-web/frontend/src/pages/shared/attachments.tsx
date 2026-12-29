// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Card, Facts, Section } from "@/ui/layout";
import { Notice } from "@/ui/status";
import { Code, CopyText } from "@/ui/text";
import { LimitSection, type Settings, StorageSection } from "../parts/records/storage-settings";

const COMMANDS = [
  ["attachments.commands.check", "ledger-server-tool attachments-check"],
  ["attachments.commands.purge", "ledger-server-tool attachments-check --purge-orphans"],
] as const;

export default function AttachmentsPage() {
  const page = useProps<Settings & { configured: boolean }>();
  const { Page } = useKit();
  const hasLimit = page.manifestLimit !== null && page.manifestLimit !== undefined;
  return (
    <Page title={t("nav.attachments")} description={t("attachments.intro")} actions={[{ label: t("attachments.deliverablesLink"), href: "/deliverables" }]}>
      {!page.configured && <Notice tone="warn">{t("attachments.notConfigured")}</Notice>}
      {page.configured && !!page.storagePath && (
        <Section title={t("attachments.summary.title")}>
          <Card>
            <Facts items={[[t("attachments.summary.storage"), <CopyText key="path" text={page.storagePath} />]]} />
          </Card>
        </Section>
      )}
      {!!page.storagePath && <StorageSection />}
      {hasLimit && <LimitSection />}
      {page.configured && (
        <Section title={t("attachments.commands.check")} description={t("attachments.commands")}>
          <ul className="space-y-2">
            {COMMANDS.map(([name, command]) => (
              <li key={command} className="flex flex-wrap items-center gap-x-3">
                <span>{t(name)}</span>
                <Code className="break-all">{command}</Code>
              </li>
            ))}
          </ul>
        </Section>
      )}
    </Page>
  );
}
