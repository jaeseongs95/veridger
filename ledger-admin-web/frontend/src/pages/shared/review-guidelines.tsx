// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useNames } from "@/lib/labels";
import type { Refusal } from "@/lib/types";
import { Empty } from "@/ui/layout";
import { Markdown } from "@/ui/markdown";
import { LongText } from "@/ui/more";
import { Time } from "@/ui/text";
import { GuidelinesForm } from "../parts/records/guidelines-form";

interface Props extends Refusal {
  current: { version: number; text: string; savedBy: string; savedAt: string; inEffect: boolean } | null;
  form: { guidelines: string; version: number };
  maxLength: number;
}

export default function ReviewGuidelinesPage() {
  const { current, form, maxLength, formErrorDetail, app } = useProps<Props>();
  const { Page } = useKit();
  const names = useNames();
  // a refused save comes back with the form open, with what was sent
  const [editing, setEditing] = useState(!!formErrorDetail);
  const inEffect = current?.inEffect ? current : null;
  return (
    <Page
      title={t("reviewGuidelines.title")}
      back={{ href: "/reviews", label: t("reviewGuidelines.back") }}
      primary={editing ? undefined : { label: t("common.edit"), onSelect: () => setEditing(true) }}
    >
      <p className="max-w-[80ch] text-muted">{t("reviewGuidelines.intro")}</p>
      <p className="text-sm text-muted">
        {inEffect ? (
          <>
            {t("reviewGuidelines.current", inEffect.version, names.session(inEffect.savedBy, inEffect.savedAt))} · <Time at={inEffect.savedAt} />
          </>
        ) : (
          t("reviewGuidelines.currentNone")
        )}
      </p>
      <p className="text-sm text-muted">
        {t("reviewGuidelines.example")}{" "}
        <a href={app.sourceUrl} rel="noopener noreferrer" className="inline-flex min-h-6 touch:min-h-11 items-center text-accent underline-offset-3 hover:underline">
          {t("reviewGuidelines.source")}
        </a>
      </p>
      {editing ? (
        <GuidelinesForm initial={form} maxLength={maxLength} onClose={() => setEditing(false)} />
      ) : inEffect ? (
        <div className="rounded-lg border bg-surface p-5">
          {/* a first heading of the text stands at the top of the card without its own margin */}
          <LongText key={inEffect.text}>
            <Markdown text={inEffect.text} className="[&>:first-child]:mt-0" />
          </LongText>
        </div>
      ) : (
        <Empty title={t("reviewGuidelines.currentNone")} />
      )}
    </Page>
  );
}
