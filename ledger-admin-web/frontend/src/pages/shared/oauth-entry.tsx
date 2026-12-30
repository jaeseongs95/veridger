// SPDX-License-Identifier: AGPL-3.0-or-later
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { ButtonLink } from "@/ui/button";
import { Entry, EntryCard } from "../entry";
import { RequestFacts, type RequestProps } from "../parts/oauth/request";

export default function OAuthEntryPage() {
  const props = useProps<RequestProps & { consentHref: string }>();
  return (
    <EntryCard title={t("oauth.entry.title")} wide>
      <p className="text-muted">{t("oauth.entry.intro")}</p>
      <RequestFacts {...props} />
      <p className="text-sm text-muted">{t("oauth.entry.securityNote")}</p>
      {/* a full load, so that the cookies of the owner go with the next request */}
      <ButtonLink plain look="primary" href={props.consentHref} className="w-full">
        {t("oauth.entry.continue")}
      </ButtonLink>
    </EntryCard>
  );
}

OAuthEntryPage.layout = Entry;
