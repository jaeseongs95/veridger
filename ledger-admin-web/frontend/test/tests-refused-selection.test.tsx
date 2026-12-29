// SPDX-License-Identifier: AGPL-3.0-or-later
// What stays chosen after a refused change of many milestones.
import { screen } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { openPage } from "./page";

veridgerKind("UNIT");

const box = (name: string) => screen.getByRole("checkbox", { name: new RegExp(`Select.*${name.replaceAll(".", "\\.")}`) }) as HTMLInputElement;

test("after a refused change of many milestones only the chosen ones that have not changed meanwhile stay chosen", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8560", async () => {
  // 2.1.0 is at the version that was sent; 2.0.1 was changed after it was chosen
  await openPage("milestones", { props: { chosenMilestones: ["studio-ms-5:2", "studio-ms-4:1"], formErrorDetail: "A milestone was changed." } });

  expect(box("2.1.0").checked).toBe(true);
  expect(box("2.0.1").checked).toBe(false);
}));
