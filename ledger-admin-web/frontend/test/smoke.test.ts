// SPDX-License-Identifier: AGPL-3.0-or-later
import { screen } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { describe, expect, test } from "vitest";
import type { Device } from "@/lib/types";
import { openPage } from "./page";

veridgerKind("UNIT");

const NAMES = Object.keys(import.meta.glob("./pages/*.json")).map((path) => path.slice("./pages/".length, -".json".length));

describe.each<Device>(["desktop", "tablet", "phone"])("on a %s", (device) => {
  test.each(NAMES)("the page %s is drawn with a heading", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8557", async (name) => {
    await openPage(name, { device });
    expect(screen.getAllByRole("heading").length).toBeGreaterThan(0);
  }));
});
