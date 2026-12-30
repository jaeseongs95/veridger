// SPDX-License-Identifier: AGPL-3.0-or-later
// A refused form says when its attempt used up the re-authentication, so that the owner verifies again first.
import { screen } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { type Opened, openPage, openPart, sample } from "./page";

veridgerKind("UNIT");

const USED_UP = "This attempt used up your re-authentication.";

async function refuseReset(spent: boolean): Promise<Opened> {
  const data = await sample("oauth-settings");
  const tokenPolicy = data.props.tokenPolicy as Record<string, unknown>;
  const props = { tokenPolicy: { ...tokenPolicy, overridden: true } };
  const page = await openPage(data, { props, app: { reauthSpent: spent } });
  page.answer(() => ({ status: 409, page: { ...data, props: { ...data.props, ...props, formErrorDetail: "The content changed.", formOutdated: true } } }));
  await openPart(page.user, "Token lifetimes");
  await page.user.click(screen.getByRole("button", { name: "Reset to server config" }));
  await screen.findByText("The content changed.");
  return page;
}

test("a refused form says that its attempt used up the re-authentication", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8558", async () => {
  await refuseReset(true);
  expect(screen.queryByText(USED_UP, { exact: false })).not.toBeNull();
}));

test("a refused form that spent no re-authentication does not say so", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8559", async () => {
  await refuseReset(false);
  expect(screen.queryByText(USED_UP, { exact: false })).toBeNull();
}));
