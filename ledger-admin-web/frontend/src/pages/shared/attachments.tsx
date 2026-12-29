// SPDX-License-Identifier: AGPL-3.0-or-later
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Card, Facts, Section } from "@/ui/layout";
import { Notice, Status } from "@/ui/status";
import { Code, CopyButton, CopyText, TextLink } from "@/ui/text";
import { LimitSection, type Settings, StorageSection } from "../parts/records/storage-settings";

const COMMANDS = [
  { name: "attachments.commands.check", command: "ledger-server-tool attachments-check", warning: null },
  // this one deletes files, which the page says beside it
  { name: "attachments.commands.purge", command: "ledger-server-tool attachments-check --purge-orphans", warning: "attachments.commands.purge.warning" },
] as const;

export default function AttachmentsPage() {
  const page = useProps<Settings & { configured: boolean }>();
  const { Page } = useKit();
  const hasLimit = page.manifestLimit !== null && page.manifestLimit !== undefined;
  return (
    <Page
      title={t("nav.attachments")}
      description={
        <>
          {t("attachments.intro")} <TextLink href="/deliverables" inText>{t("attachments.deliverablesLink")}</TextLink>
        </>
      }
    >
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
            {COMMANDS.map(({ name, command, warning }) => (
              <li key={command} className="flex flex-wrap items-center gap-x-3">
                <span>{t(name)}</span>
                <Code className="break-words">{command}</Code>
                <CopyButton text={command} />
                {warning && <Status tone="warn">{t(warning)}</Status>}
              </li>
            ))}
          </ul>
        </Section>
      )}
    </Page>
  );
}
