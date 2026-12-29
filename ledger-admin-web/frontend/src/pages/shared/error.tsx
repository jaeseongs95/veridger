// SPDX-License-Identifier: AGPL-3.0-or-later
import { usePage } from "@inertiajs/react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { cameFromHere } from "@/lib/requests";
import { Button, ButtonLink } from "@/ui/button";
import { CopyText } from "@/ui/text";
import { EntryCard } from "../entry";

/** The heading says what went wrong; a status without one of its own keeps the general heading. */
const titleKey = (status: number) => {
  if (status >= 500) return "error.title.server";
  return [403, 404, 409].includes(status) ? `error.title.${status}` : "error.page.title";
};

/**
 * A request that did not succeed: what happened, and the ways out of it. A signed-in owner keeps the menu of the console, as on
 * any other page, so the way on is one click and the menu stays where it was; anyone else sees the page without a menu.
 */
export default function ErrorPage() {
  const { app, status, code, detail, traceId } = useProps<{ status: number; code: string | null; detail: string; traceId: string | null }>();
  const { url } = usePage();
  const signIn = !app.signedIn || status === 401 || url.startsWith("/login");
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
        <ButtonLink look="primary" plain href={signIn ? "/login" : "/"}>
          {t(signIn ? "login.title" : "error.page.home")}
        </ButtonLink>
        {history.length > 1 && cameFromHere() && <Button onClick={() => history.back()}>{t("common.back")}</Button>}
        {/* a failure of the server may pass, so the same address can be asked for again */}
        {status >= 500 && <Button onClick={() => location.reload()}>{t("error.page.retry")}</Button>}
      </div>
    </EntryCard>
  );
}

ErrorPage.withoutMenu = (props: Record<string, unknown>) => !(props.app as { signedIn?: boolean } | undefined)?.signedIn || props.status === 401;
