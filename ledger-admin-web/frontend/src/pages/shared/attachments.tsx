// SPDX-License-Identifier: AGPL-3.0-or-later
import { Fragment } from "react";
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
  {
    name: "attachments.commands.purge",
    command: "ledger-server-tool attachments-check --purge-orphans",
    warning: "attachments.commands.purge.warning",
  },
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
              <li key={command} className="space-y-1">
                <p className="flex flex-wrap items-center gap-x-3">
                  <span>{t(name)}</span>
                  {warning && <Status tone="warn">{t(warning)}</Status>}
                </p>
                <div className="flex max-w-160 flex-wrap items-start gap-2 rounded-md border bg-sunken py-2 pr-1 pl-3">
                  {/* a narrow screen breaks the command between its words, never inside an option at its hyphen */}
                  <Code className="min-w-0 flex-auto py-1">
                    <span className="sr-only select-none">{command}</span>
                    <span aria-hidden="true">
                      {command.split(" ").map((word) => (
                        <Fragment key={word}>
                          <span className="inline-block max-w-full">{word}</span>{" "}
                        </Fragment>
                      ))}
                    </span>
                  </Code>
                  <span className="flex items-center gap-1 py-2">
                    <CopyButton text={command} />
                  </span>
                </div>
              </li>
            ))}
          </ul>
        </Section>
      )}
    </Page>
  );
}
