// SPDX-License-Identifier: AGPL-3.0-or-later
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { beforeEach, expect, test } from "vitest";
import type { Filter } from "@/devices/kit";
import { loadMessages } from "@/lib/i18n";
import { href } from "@/lib/links";
import { isActive, parametersOf, valueText } from "@/records/filters";

veridgerKind("UI");

// without the texts a text is told by its key, which a broken key would look like as well
beforeEach(() => loadMessages("ko"));

const filter: Filter = {
  type: "select",
  multiple: true,
  name: "status",
  label: "상태",
  value: ["OPEN", "RESOLVED"],
  options: [
    { value: "", label: "전체" },
    { value: "OPEN", label: "열림" },
    { value: "RESOLVED", label: "해결" },
  ],
};

test("고른 값 두 개는 같은 이름의 주소 매개변수 두 개가 되고, 비우면 주소에서 빠진다", veridgerCase("PG_LEDGER_MCP-TC-UI-0178", () => {
  expect(href("/issues", parametersOf(filter))).toBe("/issues?status=OPEN&status=RESOLVED");
  expect(href("/issues", parametersOf({ ...filter, value: [] }))).toBe("/issues");
}));

test("여러 값을 고른 필터는 첫 값과 나머지 건수를 말하고, 빈 목록은 좁힌 것으로 치지 않는다", veridgerCase("PG_LEDGER_MCP-TC-UI-0179", () => {
  expect(valueText(filter)).toBe("열림 외 1건");
  expect(isActive(filter)).toBe(true);
  expect(isActive({ ...filter, value: [] })).toBe(false);
  expect(isActive({ ...filter, value: [""] })).toBe(false);
}));
