// SPDX-License-Identifier: AGPL-3.0-or-later
import { RefreshCw } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { isHttp } from "@/lib/links";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Form, usePageForm } from "@/ui/form";
import { Card, Disclosure, Facts, Section } from "@/ui/layout";
import { Badge, Notice, type Tone } from "@/ui/status";
import { Code, CopyText, Time } from "@/ui/text";
import { useUpdatePoll } from "../parts/updates/poll";

interface Update {
  currentVersion: string;
  currentSchemaVersion: number;
  repository: string;
  availability: string;
  latestVersion: string;
  releaseUrl: string;
  canApply: boolean;
  queueStatus: { state: string; targetVersion: string; updatedAt: string; detail: string };
  stagingErrorKey: string;
}

const AVAILABILITY: Record<string, Tone> = { UPDATE_AVAILABLE: "warn", SCHEMA_MIGRATION_REQUIRED: "bad", CHECK_FAILED: "bad" };
const QUEUE: Record<string, Tone> = { STAGING: "warn", PENDING: "warn", FAILED: "bad", ROLLED_BACK: "bad", RECOVERY_REQUIRED: "bad", UNKNOWN: "bad" };

function ApplyDialog({ update, onClose }: { update: Update; onClose: () => void }) {
  const form = usePageForm("/updates/apply", {}, { onSaved: onClose });
  return (
    // the dialog stays while the update starts
    <Dialog open onClose={() => !form.busy && onClose()} title={t("updates.modal.title")} description={t("updates.modal.help")}>
      <Form
        form={form}
        save={t(form.busy ? "updates.modal.submitting" : "updates.modal.submit")}
        extra={
          <Button onClick={onClose} disabled={form.busy}>
            {t("common.cancel")}
          </Button>
        }
      >
        <Facts
          items={[
            [t("updates.currentVersion"), <Code key="current">{update.currentVersion}</Code>],
            [t("updates.latestVersion"), <Code key="latest">{update.latestVersion}</Code>],
          ]}
        />
        {form.busy && <Notice>{t("updates.modal.submittingStatus")}</Notice>}
      </Form>
    </Dialog>
  );
}

function Queue({ update }: { update: Update }) {
  const { state, targetVersion, updatedAt, detail } = update.queueStatus;
  const trouble = useUpdatePoll(state, update.currentVersion);
  return (
    <Section title={t("updates.section.hostUpdater")} actions={<Badge tone={QUEUE[state] ?? "neutral"}>{label("updateQueue", state)}</Badge>}>
      <Card className="space-y-4">
        <p className="text-sm text-muted">{t("updates.hostUpdater.short")}</p>
        {(state === "STAGING" || state === "PENDING") && (
          <div role="status">
            <Notice>{trouble ?? t(state === "STAGING" ? "updates.staging.help" : "updates.pending.help")}</Notice>
          </div>
        )}
        {state === "RECOVERY_REQUIRED" && (
          <Notice tone="bad" alert title={t("updates.recoveryRequired.title")}>
            {t("updates.recoveryRequired.help")}
          </Notice>
        )}
        {state === "UNKNOWN" && (
          <Notice tone="bad" alert title={t("updates.unknownState.title")}>
            {t("updates.unknownState.help")}
          </Notice>
        )}
        {(state === "FAILED" || state === "ROLLED_BACK") && <Notice tone="warn">{t("updates.failedOrRolledBack.help")}</Notice>}
        {state !== "IDLE" && (
          <Facts
            items={[
              !!targetVersion && [t("updates.queue.target"), <Code key="target">{targetVersion}</Code>],
              !!updatedAt && [t("updates.queue.at"), <Time key="at" at={updatedAt} full />],
              !!detail && [t("updates.queue.detail"), <span key="detail" className="break-words">{detail}</span>],
            ]}
          />
        )}
      </Card>
    </Section>
  );
}

export default function UpdatesPage() {
  const { Page } = useKit();
  const { update, updateErrorKey } = useProps<{ update: Update; updateErrorKey?: string | null }>();
  const [applying, setApplying] = useState(false);
  const error = updateErrorKey || update.stagingErrorKey;
  return (
    <Page
      title={t("nav.updates")}
      description={t("updates.subtitle")}
      primary={update.canApply ? { label: t("updates.action.updateNow"), onSelect: () => setApplying(true) } : undefined}
      // a server with the check turned off answers the same every time it is asked
      actions={[update.availability !== "DISABLED" && { label: t("updates.action.recheck"), icon: <RefreshCw />, href: "/updates" }]}
    >
      {error && (
        <Notice tone="bad" alert>
          {t(error)}
        </Notice>
      )}
      <Section title={t("updates.section.version")} actions={<Badge tone={AVAILABILITY[update.availability] ?? "neutral"}>{label("updateAvailability", update.availability)}</Badge>}>
        <Card className="space-y-4">
          <Facts
            items={[
              [t("updates.currentVersion"), <Code key="current">{update.currentVersion}</Code>],
              [
                t("updates.latestVersion"),
                <span key="latest" className="flex flex-wrap items-center gap-3">
                  {update.latestVersion ? <Code>{update.latestVersion}</Code> : <span className="text-muted">{t(update.availability === "DISABLED" ? "updates.notChecked" : "common.noneValue")}</span>}
                  {isHttp(update.releaseUrl) && (
                    <a href={update.releaseUrl} rel="noopener noreferrer" className="inline-flex min-h-6 touch:min-h-11 items-center text-accent underline">
                      {t("updates.releaseNotes")}
                    </a>
                  )}
                </span>,
              ],
              [t("updates.repository"), <Code key="repository">{update.repository}</Code>],
              [t("updates.schemaVersion"), <Code key="schema">{`V${update.currentSchemaVersion}`}</Code>],
            ]}
          />
          {update.availability === "SCHEMA_MIGRATION_REQUIRED" && (
            <Notice tone="warn" title={t("updates.schemaBlocked.title")}>
              {t("updates.schemaBlocked.short")}
            </Notice>
          )}
          {update.availability === "CHECK_FAILED" && <Notice tone="warn">{t("updates.checkFailed.short")}</Notice>}
          {update.availability === "DISABLED" && (
            <div className="space-y-2">
              <p className="text-sm text-muted">{t("updates.disabled.help")}</p>
              <Disclosure plain title={t("updates.disabled.settingName")}>
                <CopyText text="ledger.admin.update.enabled=true" />
              </Disclosure>
            </div>
          )}
        </Card>
      </Section>
      <Queue update={update} />
      {applying && <ApplyDialog update={update} onClose={() => setApplying(false)} />}
    </Page>
  );
}
