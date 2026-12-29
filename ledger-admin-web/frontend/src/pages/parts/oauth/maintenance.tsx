// SPDX-License-Identifier: AGPL-3.0-or-later
// Removals of what nobody uses; the server asks for the sign-in again for both.
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useConfirm } from "@/ui/confirm";
import type { OAuthProps } from "./types";

export function useMaintenance() {
  const { returnTo, livePendingConsents } = useProps<OAuthProps>();
  const confirm = useConfirm();
  const ask = (name: "pruneDcr" | "clearConsents", action: string, note?: string) =>
    confirm.ask({
      title: t(`confirm.${name}.title`),
      body: note ? `${t(`confirm.${name}.body`)} ${note}` : t(`confirm.${name}.body`),
      submit: t(`confirm.${name}.submit`),
      action,
      fields: { returnTo },
      sensitive: true,
    });
  return {
    actions: [
      { label: t("oauth.clients.pruneDcr"), danger: true, onSelect: () => ask("pruneDcr", "/oauth/clients/prune-dcr") },
      { label: t("oauth.consents.clear"), danger: true, onSelect: () => ask("clearConsents", "/oauth/consents/clear", t("oauth.pendingNow", livePendingConsents)) },
    ],
    dialog: confirm.dialog,
  };
}
