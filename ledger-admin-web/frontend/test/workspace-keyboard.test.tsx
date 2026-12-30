// SPDX-License-Identifier: AGPL-3.0-or-later
// The menu of a milestone and the dialog that links a record, with the keyboard.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, test, vi } from "vitest";
import { dialog, openPage, sample } from "./page";

veridgerKind("UI");

test(
  "the menu of a milestone opens, moves and closes with the keyboard, and the focus comes back to its button, also from the dialog that the menu opened",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0154", async () => {
    const page = await openPage("milestones");
    const row = screen.getByRole("checkbox", { name: "Select milestone 2.0.0" }).closest("tr")!;
    const button = within(row).getByRole("button", { name: "More actions" });
    expect(button.getAttribute("aria-expanded")).not.toBe("true");

    button.focus();
    await page.user.keyboard("{ArrowDown}");
    await screen.findByRole("menu");
    expect(button.getAttribute("aria-expanded")).toBe("true");
    await waitFor(() => expect(document.activeElement?.textContent).toBe("Edit"));
    await page.user.keyboard("{ArrowDown}");
    await waitFor(() => expect(document.activeElement?.textContent).toBe("Close…"));
    await page.user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("menu")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(button));

    await page.user.keyboard("{Enter}");
    await screen.findByRole("menu");
    await waitFor(() => expect(document.activeElement?.textContent).toBe("Edit"));
    await page.user.keyboard("{Enter}");
    const form = await dialog("Edit milestone");
    expect((within(form).getByRole("textbox", { name: /Milestone name/ }) as HTMLInputElement).value).toBe("2.0.0");
    await page.user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(button));
  }),
);

test(
  "the link dialog offers what a number or a title finds, not what is linked already, sends only a chosen one, and the tab then shows it",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0155", async () => {
    const data = await sample("ms-issues");
    const found = vi.spyOn(globalThis, "fetch").mockResolvedValue(
      new Response(
        JSON.stringify([
          { id: "STUDIO-I-0901", title: "Slow start of the server", state: "OPEN", linked: false },
          { id: "STUDIO-I-0902", title: "Slow search of records", state: "OPEN", linked: true },
        ]),
      ),
    );
    const page = await openPage(data);
    const linked = await sample("ms-issues");
    linked.props.items = [{ id: "STUDIO-I-0901", title: "Slow start of the server", state: "OPEN", severity: "P2" }];
    page.answer(() => ({ page: linked }));

    screen.getByRole("button", { name: "Link an existing Issue…" }).focus();
    await page.user.keyboard("{Enter}");
    const form = await dialog("Link an existing Issue");
    const search = within(form).getByRole("searchbox", { name: /Find by title or ID/ });
    await waitFor(() => expect(document.activeElement).toBe(search));
    await page.user.keyboard("slow");
    await within(form).findByRole("radiogroup");
    expect(String(found.mock.calls.at(-1)![0])).toContain("/milestones/workspace/candidates?");
    expect(String(found.mock.calls.at(-1)![0])).toContain("q=slow");
    const [free, taken] = within(form).getAllByRole("radio") as HTMLInputElement[];
    expect(free!.disabled).toBe(false);
    expect(taken!.disabled).toBe(true);
    const send = within(form).getByRole("button", { name: "Link" }) as HTMLButtonElement;
    expect(send.disabled).toBe(true);

    await page.user.tab();
    expect(document.activeElement).toBe(free);
    await page.user.keyboard(" ");
    expect(send.disabled).toBe(false);
    await page.user.keyboard("{Enter}");
    await waitFor(() => expect(page.sent).toHaveLength(1));
    expect(page.sent[0]!.form).toMatchObject({ itemId: "STUDIO-I-0901", milestoneId: "studio-ms-3", project: "STUDIO" });
    expect(await screen.findByRole("link", { name: "Slow start of the server" })).toBeTruthy();
    found.mockRestore();
  }),
);
