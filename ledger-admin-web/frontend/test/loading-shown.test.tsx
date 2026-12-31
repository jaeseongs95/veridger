// SPDX-License-Identifier: AGPL-3.0-or-later
// What asks the server without leaving the page says that it is at it, where it is shown and to a screen reader.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, expect, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import { openPage, openPart, sample } from "./page";

veridgerKind("UNIT");

beforeEach(() => localStorage.clear());
afterEach(() => {
  vi.restoreAllMocks();
  Reflect.deleteProperty(window, "PublicKeyCredential");
});

/** A server that answers only when told to. */
function heldServer() {
  const waiting: ((answer: Response) => void)[] = [];
  const asked = vi.spyOn(globalThis, "fetch").mockImplementation(() => new Promise<Response>((resolve) => waiting.push(resolve)));
  return { asked, answer: (response: Response) => waiting.shift()!(response) };
}

const told = (scope: HTMLElement) => within(scope).getAllByRole("status").map((one) => one.textContent);

test(
  "the search says that it is searching until the answer is there",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-9801", async () => {
    const server = heldServer();
    const { user } = await openPage("issues");
    await user.keyboard("/");
    const box = await screen.findByRole("dialog", { name: t("ui.find") });
    await user.type(within(box).getByRole("combobox", { name: t("ui.find") }), "no such words");
    await waitFor(() => expect(told(box)).toContain(t("ui.find.busy")));
    server.answer(Response.json({ items: [], more: false }));
    await waitFor(() => expect(told(box)).toContain(t("ui.nothingFound")));
    expect(told(box)).not.toContain(t("ui.find.busy"));
  }),
);

test(
  "the link dialog says that it is searching, and after a failure offers to search again",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-9802", async () => {
    const server = heldServer();
    vi.spyOn(console, "error").mockImplementation(() => {});
    const { user } = await openPage(await sample("ms-issues"));
    await user.click(screen.getByRole("button", { name: "Link an existing Issue…" }));
    const form = await screen.findByRole("dialog", { name: "Link an existing Issue" });
    await user.type(within(form).getByRole("searchbox"), "slow");
    await waitFor(() => expect(told(form)).toContain(t("ui.find.busy")));
    server.answer(new Response(null, { status: 503 }));
    await waitFor(() => expect(told(form)).toContain(t("milestones.link.failed")));
    await user.click(within(form).getByRole("button", { name: t("error.page.retry") }));
    await waitFor(() => expect(server.asked).toHaveBeenCalledTimes(2));
    expect(document.activeElement).toBe(within(form).getByRole("searchbox"));
    server.answer(Response.json([]));
    await waitFor(() => expect(told(form)).toContain(t("milestones.link.none")));
  }),
);

test(
  "the search of a specification says that it is searching, that nothing was found, and that it failed with a way to search again",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-9803", async () => {
    const server = heldServer();
    vi.spyOn(console, "error").mockImplementation(() => {});
    const { user } = await openPage("test-case");
    await openPart(user, "Linked records");
    await user.click(screen.getByRole("tab", { name: /^Specs/ }));
    const region = screen.getByRole("region", { name: t("tests.cases.specs") });
    const field = within(region).getByRole("textbox", { name: t("tests.cases.specId") });
    await user.type(field, "nothing");
    await waitFor(() => expect(told(region)).toContain(t("ui.find.busy")));
    server.answer(Response.json({ items: [], more: false }));
    await waitFor(() => expect(told(region)).toContain(t("ui.nothingFound")));

    await user.type(field, " more");
    await waitFor(() => expect(server.asked).toHaveBeenCalledTimes(2));
    server.answer(new Response(null, { status: 503 }));
    await waitFor(() => expect(told(region)).toContain(t("ui.find.failed")));
    await user.click(within(region).getByRole("button", { name: t("error.page.retry") }));
    await waitFor(() => expect(server.asked).toHaveBeenCalledTimes(3));
    expect(document.activeElement).toBe(field);
  }),
);

test(
  "a screen reader is told that a passkey is waited for",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-9804", async () => {
    Object.defineProperty(window, "PublicKeyCredential", { configurable: true, value: class {} });
    heldServer();
    const { user } = await openPage("passkeys", { props: { enrolling: true } });
    await user.click(screen.getByRole("button", { name: "Register" }));
    await waitFor(() => expect(told(document.body)).toContain(t("passkey.busy")));
  }),
);
