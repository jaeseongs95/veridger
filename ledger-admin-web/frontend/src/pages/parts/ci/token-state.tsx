// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { Status } from "@/ui/status";

interface Lasting {
  isRevoked: boolean;
  expiresAt: string;
}

export const isLive = (token: Lasting, now: string) => !token.isRevoked && Date.parse(token.expiresAt) > Date.parse(now);

/** The state of an upload token, the same in the list of a project and in the list of all projects. */
export function TokenState({ token, now }: { token: Lasting; now: string }) {
  if (token.isRevoked) return <Status tone="bad">{t("oauth.status.revoked")}</Status>;
  if (isLive(token, now)) return <Status tone="good">{t("oauth.status.live")}</Status>;
  return <Status tone="neutral">{t("oauth.status.expired")}</Status>;
}
