// SPDX-License-Identifier: AGPL-3.0-or-later
import { ChevronRight } from "lucide-react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, useNames } from "@/lib/labels";
import { ButtonLink } from "@/ui/button";
import { Empty, Section } from "@/ui/layout";
import { None, Time } from "@/ui/text";
import { useDetails } from "./common";
import type { AuditEntry, OAuthProps } from "./types";

export function Audit() {
  const { auditEntries, auditNextHref, auditActorMethods, projectNames } = useProps<OAuthProps>();
  const { Records } = useKit();
  const names = useNames();
  const actor = (entry: AuditEntry) => <span title={entry.actor}>{names.session(entry.actor, entry.at)}</span>;
  const operation = (entry: AuditEntry) => label("ownerAction", entry.operation);
  const subject = (entry: AuditEntry) => projectNames[entry.subject.trim()] ?? label("auditSubject", entry.subject);
  const method = (entry: AuditEntry) => label("signInMethod", auditActorMethods[entry.id]);
  const details = useDetails<AuditEntry>(operation, (entry) => [
    [t("oauth.audit.subject"), <span key="subject" title={entry.subject}>{subject(entry)}</span>],
    [t("oauth.audit.method"), method(entry)],
    [t("oauth.audit.actor"), actor(entry)],
    [t("oauth.audit.at"), <Time key="at" at={entry.at} full />],
    [t("oauth.audit.detail"), entry.detail ? <span key="detail" className="break-words whitespace-pre-line">{entry.detail}</span> : <None key="detail" />],
  ]);
  return (
    <Section title={t("oauth.audit.title")} description={t("oauth.audit.intro")}>
      <Records
        label={t("oauth.audit.title")}
        rows={auditEntries}
        rowKey={(entry) => entry.id}
        columns={[
          { key: "operation", header: t("oauth.audit.operation"), main: true, cell: operation },
          { key: "subject", header: t("oauth.audit.subject"), cell: (entry) => <span className="block max-w-56 truncate" title={entry.subject}>{subject(entry)}</span> },
          { key: "method", header: t("oauth.audit.method"), cell: method },
          { key: "actor", header: t("oauth.audit.actor"), desktopOnly: true, cell: actor },
          { key: "at", header: t("oauth.audit.at"), cell: (entry) => <Time at={entry.at} /> },
          { key: "detail", header: t("oauth.audit.detail"), desktopOnly: true, cell: (entry) => (entry.detail ? <span className="block max-w-64 truncate" title={entry.detail}>{entry.detail}</span> : <None />) },
        ]}
        item={(entry) => ({ title: operation(entry), subtitle: subject(entry), facts: [<Time key="at" at={entry.at} />, actor(entry), method(entry)] })}
        actions={(entry) => [{ label: t("oauth.details"), onSelect: () => details.open(entry) }]}
        empty={<Empty title={t("oauth.audit.none")} />}
      />
      {auditNextHref && (
        <nav aria-label={t("paging.label")} className="flex justify-end">
          <ButtonLink href={auditNextHref} icon={<ChevronRight />}>
            {t("paging.next")}
          </ButtonLink>
        </nav>
      )}
      {details.dialog}
    </Section>
  );
}
