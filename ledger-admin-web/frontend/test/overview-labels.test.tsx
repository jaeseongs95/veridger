// SPDX-License-Identifier: AGPL-3.0-or-later
// The words for closed sets of values in both languages.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, test } from "vitest";
import { choose, dialog, type Opened, openPage, sample, severalFilter } from "./page";

veridgerKind("INT");

/** The codes that are sent for the parameter after the choices with these words are pressed in the filter of this name. */
async function sentFor({ user, sent }: Opened, parameter: string, name: string, ...words: string[]) {
  const before = sent.length;
  await choose(user, severalFilter(name), ...words);
  // the choices of one list are asked for once, when it closes
  await waitFor(() => expect(sent).toHaveLength(before + 1));
  return new URL(sent.at(-1)!.url, "http://console.test").searchParams.getAll(parameter);
}

test(
  "the words of the closed sets and of the common codes are shown in Korean or English while the codes that are sent stay the same",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7541", async () => {
    let issues = await openPage("issues", { app: { locale: "ko" } });
    expect(await sentFor(issues, "status", "상태", "열림", "검증됨")).toEqual(["OPEN", "VERIFIED"]);
    await issues.user.click(screen.getByRole("button", { name: "필터 더 보기" }));
    expect(await screen.findByRole("textbox", { name: "작업 ID" })).toBeTruthy();

    issues = await openPage("issues");
    expect(await sentFor(issues, "status", "Status", "Open", "Verified")).toEqual(["OPEN", "VERIFIED"]);
    await issues.user.click(screen.getByRole("button", { name: "More filters" }));
    expect(await screen.findByRole("textbox", { name: "Task ID" })).toBeTruthy();

    const history = await openPage("history", { app: { locale: "ko" }, props: { entities: ["ISSUE", "SPEC"], ops: ["CREATE"] } });
    expect(await sentFor(history, "entity", "대상 종류", "이슈")).toEqual(["issue"]);
    expect(await sentFor(history, "op", "변경", "생성")).toEqual(["CREATE"]);

    await openPage("codes", { app: { locale: "ko" } });
    expect(screen.getByRole("button", { name: /이슈 분류/ })).toBeTruthy();
    expect(screen.getAllByText("활성").length).toBeGreaterThan(0);
    await openPage("codes");
    expect(screen.getByRole("button", { name: /Issue category/ })).toBeTruthy();

    const grants = await sample("grants");
    grants.props.scopes = ["read", "verify", "deliverable_create", "deliverable_update"];
    const page = await openPage(grants, { app: { locale: "ko" } });
    await page.user.click(screen.getByRole("button", { name: "권한 부여" }));
    const form = await dialog();
    await page.user.click(within(form).getByRole("tab", { name: /^권한 범위/ }));
    for (const [name, token] of [["검증", "verify"], ["산출물 등록", "deliverable_create"], ["산출물 수정", "deliverable_update"]] as const) {
      expect((within(form).getByRole("checkbox", { name: new RegExp(`^${name}`) }) as HTMLInputElement).value).toBe(token);
    }
  }),
);
