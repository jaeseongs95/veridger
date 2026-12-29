// SPDX-License-Identifier: AGPL-3.0-or-later
import { useEffect } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { ButtonLink } from "@/ui/button";
import { Entry, EntryCard } from "../entry";

export default function OAuthReadyPage() {
  const { completeHref } = useProps<{ completeHref: string }>();
  // the browser leaves for the client at once; the link is there when it does not
  useEffect(() => location.replace(completeHref), [completeHref]);
  return (
    <EntryCard title={t("oauth.ready.title")}>
      <p className="text-muted">{t("oauth.ready.intro")}</p>
      <ButtonLink plain look="primary" href={completeHref} className="w-full">
        {t("oauth.ready.continue")}
      </ButtonLink>
    </EntryCard>
  );
}

OAuthReadyPage.layout = Entry;
