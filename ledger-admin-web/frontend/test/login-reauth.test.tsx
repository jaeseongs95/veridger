// SPDX-License-Identifier: AGPL-3.0-or-later
// Why a re-authentication with the identity provider was not accepted.
import { screen } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { openPage, openPart } from "./page";

veridgerKind("UNIT");

test.each([
  ["en", "reauth.oidc.authTimeStale", "Add trust policy", "did not confirm a fresh sign-in"],
  ["en", "reauth.oidc.otherAccount", "Add trust policy", "signed in a different account"],
  ["ko", "reauth.oidc.authTimeStale", null, "새 로그인 확인을 받지 못해"],
])("the reason %s / %s is told where the sign-in is asked again", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8505", async (locale, reauthErrorKey, button, text) => {
  const { loadMessages, t } = await import("@/lib/i18n");
  const { user } = await openPage("project-ci", { app: { locale, reauthErrorKey } });
  await loadMessages(locale);
  await openPart(user, t("ci.oidc.title"));
  await user.click(screen.getByRole("button", { name: button ?? t("ci.oidc.add") }));
  expect((await screen.findByRole("alert")).textContent).toContain(text);
}));
