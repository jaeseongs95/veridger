// SPDX-License-Identifier: AGPL-3.0-or-later
// A form refused because its values changed keeps what it showed when it is sent again.
import { screen, waitFor } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { openPage, openPart, sample } from "./page";

veridgerKind("INT");

test("a refused reset of the token lifetimes sends again what it showed", veridgerCase("PG_LEDGER_MCP-TC-INT-10598", async () => {
  const page = await sample("oauth-settings");
  const overridden = { ...(page.props.tokenPolicy as object), overridden: true };
  const { user, sent } = await openPage(page, { props: { tokenPolicy: overridden, resetTokenPolicyForm: { shown: "as-first-shown", returnTo: null } } });

  await openPart(user, t("oauth.tokenPolicy.title"));
  await user.click(screen.getByRole("button", { name: t("oauth.tokenPolicy.reset") }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form.shown).toBe("as-first-shown");
}));
