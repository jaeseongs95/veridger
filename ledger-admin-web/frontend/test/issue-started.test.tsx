// SPDX-License-Identifier: AGPL-3.0-or-later
// An issue that work has started on (ACTIVE), in the list and on its page.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, test } from "vitest";
import { choose, openPage, sample, severalFilter, withProps } from "./page";

veridgerKind("INT");

test.each([
  ["ko", "상태", "진행 중"],
  ["en", "Status", "In progress"],
] as const)("a started issue is named in the language %s in the filter and the list, and on its page", veridgerCase("PG_LEDGER_MCP-TC-INT-NEWW02", async (locale, filter, name) => {
  const list = await sample("issues");
  const shown = list.props.page as { items: object[] };
  const items = [{ ...shown.items[0], status: "ACTIVE" }];
  const { sent, user } = await openPage(
    withProps(list, { statuses: ["OPEN", "ACTIVE"], page: { ...shown, items, matchingCount: items.length } }),
    { app: { locale } },
  );

  expect(within(screen.getByRole("table")).getByText(name)).toBeDefined();
  await choose(user, severalFilter(filter), name);
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(new URL(sent[0]!.url, "http://console.test").searchParams.get("status")).toBe("ACTIVE");

  const detail = await sample("issue");
  // nothing else on the page has a state whose name could stand in for that of the issue
  await openPage(withProps(detail, { issue: { ...(detail.props.issue as object), status: "ACTIVE", recentChanges: [] }, linkedRecords: [] }), { app: { locale } });

  expect(screen.getAllByText(name)).not.toHaveLength(0);
  expect(screen.queryByText("ACTIVE")).toBeNull();
}));
