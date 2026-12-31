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

/** A server that answers only when told to, and then the request that the screen is waiting for. */
function heldServer() {
  const held: { words: string | null; signal?: AbortSignal | null; answer: (response: Response) => void }[] = [];
  const asked = vi.spyOn(globalThis, "fetch").mockImplementation(
    (address, init) =>
      new Promise<Response>((answer) =>
        held.push({ words: new URL(String(address), location.origin).searchParams.get("q"), signal: init?.signal, answer }),
      ),
  );
  /** Waits until the request for these words is sent; those of words that were typed on are ended and stay unanswered. */
  const answer = async (words: string, response: Response) => {
    const at = () => held.findIndex((one) => one.words === words && !one.signal?.aborted);
    await waitFor(() => expect(at(), `a request for "${words}"`).toBeGreaterThanOrEqual(0));
    held.splice(at(), 1)[0]!.answer(response);
  };
  return { asked, answer };
}

const told = (scope: HTMLElement) => within(scope).getAllByRole("status").map((one) => one.textContent);

test(
  "the search says that it is searching until the answer is there",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8791", async () => {
    const server = heldServer();
    const { user } = await openPage("issues");
    await user.keyboard("/");
    const box = await screen.findByRole("dialog", { name: t("ui.find") });
    await user.type(within(box).getByRole("combobox", { name: t("ui.find") }), "no such words");
    await waitFor(() => expect(told(box)).toContain(t("ui.find.busy")));
    await server.answer("no such words", Response.json({ items: [], more: false }));
    await waitFor(() => expect(told(box)).toContain(t("ui.nothingFound")));
    expect(told(box)).not.toContain(t("ui.find.busy"));
  }),
);

test(
  "the link dialog says that it is searching, and after a failure offers to search again",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8792", async () => {
    const server = heldServer();
    vi.spyOn(console, "error").mockImplementation(() => {});
    const { user } = await openPage(await sample("ms-issues"));
    await user.click(screen.getByRole("button", { name: "Link an existing Issue…" }));
    const form = await screen.findByRole("dialog", { name: "Link an existing Issue" });
    await user.type(within(form).getByRole("searchbox"), "slow");
    await waitFor(() => expect(told(form)).toContain(t("ui.find.busy")));
    await server.answer("slow", new Response(null, { status: 503 }));
    await waitFor(() => expect(told(form)).toContain(t("milestones.link.failed")));
    const sent = server.asked.mock.calls.length;
    await user.click(within(form).getByRole("button", { name: t("error.page.retry") }));
    expect(document.activeElement).toBe(within(form).getByRole("searchbox"));
    await server.answer("slow", Response.json([]));
    expect(server.asked).toHaveBeenCalledTimes(sent + 1);
    await waitFor(() => expect(told(form)).toContain(t("milestones.link.none")));
  }),
);

test(
  "the search of a specification says that it is searching, that nothing was found, and that it failed with a way to search again",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8793", async () => {
    const server = heldServer();
    vi.spyOn(console, "error").mockImplementation(() => {});
    const { user } = await openPage("test-case");
    await openPart(user, "Linked records");
    await user.click(screen.getByRole("tab", { name: /^Specs/ }));
    const region = screen.getByRole("region", { name: t("tests.cases.specs") });
    const field = within(region).getByRole("textbox", { name: t("tests.cases.specId") });
    await user.type(field, "nothing");
    await waitFor(() => expect(told(region)).toContain(t("ui.find.busy")));
    await server.answer("nothing", Response.json({ items: [], more: false }));
    await waitFor(() => expect(told(region)).toContain(t("ui.nothingFound")));

    await user.type(field, " more");
    await server.answer("nothing more", new Response(null, { status: 503 }));
    await waitFor(() => expect(told(region)).toContain(t("ui.find.failed")));
    const sent = server.asked.mock.calls.length;
    await user.click(within(region).getByRole("button", { name: t("error.page.retry") }));
    expect(document.activeElement).toBe(field);
    await waitFor(() => expect(server.asked).toHaveBeenCalledTimes(sent + 1));
  }),
);

test(
  "a screen reader is told that a passkey is waited for",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8794", async () => {
    Object.defineProperty(window, "PublicKeyCredential", { configurable: true, value: class {} });
    heldServer();
    const { user } = await openPage("passkeys", { props: { enrolling: true } });
    await user.click(screen.getByRole("button", { name: "Register" }));
    await waitFor(() => expect(told(document.body)).toContain(t("passkey.busy")));
  }),
);
