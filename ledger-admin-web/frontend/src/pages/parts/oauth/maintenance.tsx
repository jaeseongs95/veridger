// SPDX-License-Identifier: AGPL-3.0-or-later
// Removals of what nobody uses; the server asks for the sign-in again for both.
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { useConfirm } from "@/ui/confirm";
import type { OAuthProps } from "./types";

export function useMaintenance() {
  const { returnTo, livePendingConsents, liveDynamicClients } = useProps<OAuthProps>();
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
      // how many of them are unused is known to the server only when it removes them
      { label: t("oauth.clients.pruneDcr"), danger: true, onSelect: () => ask("pruneDcr", "/oauth/clients/prune-dcr", t("oauth.dcrNow", liveDynamicClients)) },
      // nothing waits: there is nothing to clear and no reason to sign in again
      // a dimmed item says why it is dimmed
      { label: t(livePendingConsents === 0 ? "oauth.consents.clearNone" : "oauth.consents.clear"), danger: true, disabled: livePendingConsents === 0, onSelect: () => ask("clearConsents", "/oauth/consents/clear", t("oauth.pendingNow", livePendingConsents)) },
    ],
    dialog: confirm.dialog,
  };
}
