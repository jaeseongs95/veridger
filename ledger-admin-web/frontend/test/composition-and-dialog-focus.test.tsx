// SPDX-License-Identifier: AGPL-3.0-or-later
// Enter while an input method composes, and where the focus of a dialog starts and goes back to.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { type ReactNode, useState } from "react";
import { afterEach, expect, test } from "vitest";
import { kit } from "@/devices/desktop/kit";
import { KitContext } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { ColumnHandle } from "@/records/column-handle";
import { Dialog } from "@/ui/dialog";
import { keepFocus, wayBack } from "@/ui/dialog-state";
import { dialog, endComposition, enterAfterComposition, openPage } from "./page";

veridgerKind("UI");

/** The default of the browser for Enter in a form: it sends the form unless the key was held back. */
function sends(input: HTMLElement, passed: boolean) {
  if (passed && input instanceof HTMLInputElement && input.form) act(() => input.form!.requestSubmit());
  return passed;
}

const enter = (input: HTMLInputElement, composing: { isComposing?: boolean } = {}) =>
  sends(input, fireEvent.keyDown(input, { key: "Enter", ...composing }));

/** The Enter that Safari sends just after a composition has ended, without isComposing (WebKit bug 165004). */
function safariEnter(input: HTMLElement) {
  endComposition(input);
  return sends(input, enterAfterComposition(input, 5));
}

/** An Enter long enough after the last composition to be a key of its own. */
const laterEnter = (input: HTMLElement) => sends(input, enterAfterComposition(input, 60));

/** Counts the forms that the browser would send itself. */
let posted: (string | undefined)[] = [];
const browser = (event: Event) => {
  if (!event.defaultPrevented) posted.push((event as SubmitEvent).submitter?.getAttribute("value") ?? undefined);
  event.preventDefault();
};
afterEach(() => {
  cleanup();
  window.removeEventListener("submit", browser);
  posted = [];
});

test(
  "Enter that only ends a composed letter does not search, and the Enter after it searches once",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0159", async () => {
    const { sent } = await openPage("issues");
    const box = within(document.querySelector<HTMLElement>("search")!).getByRole<HTMLInputElement>("textbox");
    fireEvent.change(box, { target: { value: "한글" } });

  expect(enter(box, { isComposing: true }), "while composing").toBe(false);
  expect(safariEnter(box), "Safari, after the composition has ended").toBe(false);
  expect(sent).toHaveLength(0);

  laterEnter(box);
  await waitFor(() => expect(sent).toHaveLength(1));
}));

test("Enter that only ends a composed letter does not apply the filters of a phone", veridgerCase("PG_LEDGER_MCP-TC-UI-0160", async () => {
  const { user, sent } = await openPage("issues", { device: "phone" });
  await user.click(screen.getByRole("button", { name: new RegExp(`^${t("ui.filters")}`) }));
  const field = (await dialog(t("ui.filters"))).querySelector<HTMLElement>("form input, form select")!;

  expect(fireEvent.keyDown(field, { key: "Enter", isComposing: true })).toBe(false);
  expect(safariEnter(field)).toBe(false);
  expect(laterEnter(field)).toBe(true);
  expect(sent).toHaveLength(0);
}));

test(
  "Enter in a composed letter never approves a connection, and a second press of the approval sends nothing",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0161", async () => {
    const { user } = await openPage("oauth-consent");
    const form = document.getElementById("oauth-consent-form") as HTMLFormElement;
    const author = within(form).getByRole<HTMLInputElement>("textbox", { name: t("oauth.consent.authorLabel") });
    fireEvent.change(author, { target: { value: "한글" } });
    window.addEventListener("submit", browser);

  expect(enter(author, { isComposing: true })).toBe(false);
  expect(safariEnter(author)).toBe(false);
  expect(posted).toHaveLength(0);

  const approve = form.querySelector<HTMLButtonElement>('button[value="approve"]')!;
  await user.click(approve);
  await user.click(approve);
  await user.click(form.querySelector<HTMLButtonElement>('button[value="deny"]')!);
  expect(posted).toEqual(["approve"]);

  // the browser shows the page again from its history: it can be sent again
  fireEvent(window, new Event("pageshow"));
  await user.click(approve);
  expect(posted).toEqual(["approve", "approve"]);
}));

test(
  "the name of a preset on the consent page is saved by a finished Enter only, and once",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0162", async () => {
    await openPage("oauth-consent", { props: { consentPreset: { name: "읽기", project: "" }, formErrorDetail: "taken" } });
    const name = within(await dialog(t("grants.presets.editor.addTitle"))).getByRole<HTMLInputElement>("textbox", {
      name: t("grants.presets.field.name"),
    });
    window.addEventListener("submit", browser);

  expect(enter(name, { isComposing: true })).toBe(false);
  expect(safariEnter(name)).toBe(false);
  expect(posted).toHaveLength(0);
  laterEnter(name);
  enter(name);
  expect(posted).toHaveLength(1);
}));

const inKit = (node: ReactNode) => render(node, { wrapper: ({ children }) => <KitContext value={kit}>{children}</KitContext> });

const handle = (
  <table>
    <thead>
      <tr>
        <th>
          <ColumnHandle name="ID" width={120} preview={() => {}} commit={() => {}} restore={() => {}} />
        </th>
      </tr>
    </thead>
  </table>
);

test(
  "a dialog with a table starts at the way to close it, never at the hidden slider of a column width, and tells that it is modal",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0163", async () => {
    inKit(
      <Dialog open onClose={() => {}} title="Checks">
        {handle}
      </Dialog>,
    );
    const box = await dialog("Checks");
    expect(box.getAttribute("aria-modal")).toBe("true");
    await waitFor(() => expect(document.activeElement).toBe(within(box).getByRole("button", { name: t("common.close") })));
  }),
);

test(
  "a dialog starts at its chosen tab, else at its first field, past a slider of a column width",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0164", async () => {
    const view = inKit(
      <Dialog open onClose={() => {}} title="Tabs">
        <div role="tablist">
          <button type="button" role="tab" aria-selected="true">
            Purposes
          </button>
        </div>
        {handle}
        <input aria-label="Find" />
      </Dialog>,
    );
    await waitFor(() => expect(document.activeElement).toBe(screen.getByRole("tab")));
    view.unmount();

  inKit(
    <Dialog open onClose={() => {}} title="Field">
      {handle}
      <input aria-label="Find" />
    </Dialog>,
  );
  await waitFor(() => expect(document.activeElement).toBe(screen.getByRole("textbox", { name: "Find" })));
}));

/** A dialog that exists only while it is open, opened from a row that its work can take away. */
function Rows() {
  const [open, setOpen] = useState(false);
  const [gone, setGone] = useState(false);
  return (
    <main id="main" tabIndex={-1}>
      <ul>
        {!gone && (
          <li>
            <button type="button" onClick={() => setOpen(true)}>
              Open
            </button>
          </li>
        )}
      </ul>
      {open && (
        <Dialog open onClose={() => setOpen(false)} title="Row">
          <button type="button" onClick={() => setOpen(false)}>
            Done
          </button>
          <button
            type="button"
            onClick={() => {
              setGone(true);
              setOpen(false);
            }}
          >
            Remove
          </button>
        </Dialog>
      )}
    </main>
  );
}

test(
  "a dialog that is taken away gives the focus back to what opened it, or to what stands around that once it is gone",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0165", async () => {
    const user = userEvent.setup({ delay: null });
    inKit(<Rows />);
    const opener = screen.getByRole("button", { name: "Open" });

  await user.click(opener);
  await user.click(within(await dialog("Row")).getByRole("button", { name: "Done" }));
  await waitFor(() => expect(document.activeElement).toBe(opener));

  await user.click(opener);
  await user.click(within(await dialog("Row")).getByRole("button", { name: "Remove" }));
  await waitFor(() => expect(document.activeElement).toBe(screen.getByRole("main")));
}));

test(
  "what opened a dialog from a menu is the button of the menu, not the item that went with it",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0166", async () => {
    document.body.innerHTML =
      '<main id="main" tabindex="-1"><button id="more">More</button></main><div role="menu"><div role="menuitem" tabindex="-1">Edit</div></div>';
    const more = document.getElementById("more")!;
    more.focus();
    screen.getByRole("menuitem").focus();
    const way = wayBack(null);
    screen.getByRole("menu").remove();

  keepFocus(false, way);
  await waitFor(() => expect(document.activeElement).toBe(more));
}));
