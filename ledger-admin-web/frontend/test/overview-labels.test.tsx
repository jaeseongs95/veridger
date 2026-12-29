// SPDX-License-Identifier: AGPL-3.0-or-later
// The words for closed sets of values in both languages.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, within } from "@testing-library/react";
import { expect, test } from "vitest";
import { dialog, openPage, sample } from "./page";

veridgerKind("INT");

const options = (name: string) => [...(screen.getByRole("combobox", { name }) as HTMLSelectElement).options].map((one) => [one.value, one.text]);

test(
  "the words of the closed sets and of the common codes are shown in Korean or English while the codes that are sent stay the same",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7541", async () => {
    let issues = await openPage("issues", { app: { locale: "ko" } });
    expect(options("상태")).toEqual(expect.arrayContaining([["OPEN", "열림"], ["VERIFIED", "검증됨"]]));
    await issues.user.click(screen.getByRole("button", { name: "필터 더 보기" }));
    expect(await screen.findByRole("textbox", { name: "작업 ID" })).toBeTruthy();

    issues = await openPage("issues");
    expect(options("Status")).toEqual(expect.arrayContaining([["OPEN", "Open"], ["VERIFIED", "Verified"]]));
    await issues.user.click(screen.getByRole("button", { name: "More filters" }));
    expect(await screen.findByRole("textbox", { name: "Task ID" })).toBeTruthy();

    await openPage("history", { app: { locale: "ko" }, props: { entities: ["ISSUE", "SPEC"], ops: ["CREATE"] } });
    expect(options("대상 종류")).toEqual(expect.arrayContaining([["issue", "이슈"]]));
    expect(options("변경")).toEqual(expect.arrayContaining([["CREATE", "생성"]]));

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
