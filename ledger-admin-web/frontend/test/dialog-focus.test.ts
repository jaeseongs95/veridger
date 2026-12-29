// SPDX-License-Identifier: AGPL-3.0-or-later
// What a dialog does while it closes and after it.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import { keepFocus } from "@/ui/dialog-state";
import { dialog, openPage } from "./page";

veridgerKind("UNIT");

const frame = () => new Promise((done) => requestAnimationFrame(done));

test("a dialog that has closed leaves the focus alone while another one is on the screen", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8607", async () => {
  const main = document.createElement("main");
  main.id = "main";
  main.tabIndex = -1;
  const next = document.createElement("div");
  next.setAttribute("role", "dialog");
  document.body.replaceChildren(main, next);
  const closed = async () => {
    keepFocus(false);
    for (let i = 0; i < 3; i++) await frame();
  };

  await closed();
  expect(document.activeElement, "the other dialog gives it back itself").toBe(document.body);
  next.remove();
  await closed();
  expect(document.activeElement, "nothing else takes it").toBe(main);
}));

test("a dialog keeps what it showed while it closes, takes no more input, and starts anew when it is opened again", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8608", async () => {
  const { user } = await openPage("codes");
  const name = t("codes.modal.addTitle");
  const opener = screen.getByRole("button", { name });
  const field = async () => within(await dialog(name)).getByRole<HTMLInputElement>("textbox", { name: t("codes.code") });
  await user.click(opener);
  await field();

  // the browser is still fading it out
  let faded = () => {};
  const fading = { finished: new Promise<void>((done) => (faded = done)) } as unknown as Animation;
  const animations = vi.spyOn(Element.prototype, "getAnimations").mockReturnValue([fading]);
  try {
    await user.keyboard("{Escape}");
    const shown = document.querySelector<HTMLElement>("[role=dialog]")!;
    expect(shown.hasAttribute("data-open")).toBe(false);
    expect(shown.textContent).toContain(name);
    const left = shown.querySelector<HTMLInputElement>("input[type=text], input:not([type])")!;
    expect(left.closest("[inert]"), "nobody types into it or sends it any more").not.toBeNull();
    left.value = "LEFT";
    opener.click();
    await waitFor(() => expect(shown.hasAttribute("data-open")).toBe(true));
    expect((await field()).value).toBe("");
  } finally {
    animations.mockRestore();
    faded();
  }
}));
