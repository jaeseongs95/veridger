// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Button, ButtonLink } from "@/ui/button";
import { CopyText } from "@/ui/text";
import { Entry, EntryCard } from "../entry";

/** The heading says what went wrong; a status without one of its own keeps the general heading. */
const titleKey = (status: number) => {
  if (status >= 500) return "error.title.server";
  return [403, 404, 409].includes(status) ? `error.title.${status}` : "error.page.title";
};

/** A request that did not succeed: what happened, and the ways out of it. It has no menu, because it is shown to anyone. */
export default function ErrorPage() {
  const { app, status, code, detail, traceId } = useProps<{ status: number; code: string | null; detail: string; traceId: string | null }>();
  return (
    <EntryCard title={t(titleKey(status))}>
      <p role="alert">{detail}</p>
      <p className="text-sm text-muted">{[status, code].filter(Boolean).join(" · ")}</p>
      {traceId && (
        <p className="flex flex-wrap items-center gap-x-2 text-sm text-muted">
          {t("error.page.trace", "")}
          <CopyText text={traceId} />
        </p>
      )}
      <div className="flex flex-wrap gap-2">
        <ButtonLink look="primary" plain href={app.signedIn ? "/" : "/login"}>
          {t(app.signedIn ? "error.page.home" : "login.title")}
        </ButtonLink>
        {history.length > 1 && <Button onClick={() => history.back()}>{t("common.back")}</Button>}
      </div>
    </EntryCard>
  );
}

ErrorPage.layout = Entry;
