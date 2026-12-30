// SPDX-License-Identifier: AGPL-3.0-or-later
// The tabs of a page and the tabs inside one of them.
import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { afterEach, expect, test } from "vitest";
import { Parts } from "@/ui/parts";

veridgerKind("UNIT");

afterEach(() => window.history.replaceState(null, "", "/"));

const selected = (list: HTMLElement) => within(list).getAllByRole("tab").find((tab) => tab.getAttribute("aria-selected") === "true")?.textContent;

test("tabs inside a tab leave the address alone, and the tab around them stays chosen", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8610", async () => {
  const user = userEvent.setup({ delay: null });
  render(
    <Parts
      parts={[
        { key: "content", title: "Content", content: <p>the content</p> },
        {
          key: "links",
          title: "Links",
          content: (
            <Parts
              inside
              parts={[
                { key: "milestones", title: "Milestones", content: <p>the milestones</p> },
                { key: "specs", title: "Specifications", content: <p>the specifications</p> },
              ]}
            />
          ),
        },
      ]}
    />,
  );
  const [outer] = screen.getAllByRole("tablist");

  await user.click(screen.getByRole("tab", { name: "Links" }));
  expect(window.location.hash).toBe("#links");
  await user.click(screen.getByRole("tab", { name: "Specifications" }));

  expect(window.location.hash, "the address still names the tab of the page").toBe("#links");
  expect(selected(outer!)).toBe("Links");
  expect(screen.getByText("the specifications")).toBeTruthy();
}));

test("a field that the browser refuses in a closed tab opens that tab", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8611", async () => {
  const user = userEvent.setup({ delay: null });
  let sent = 0;
  render(
    <form
      onSubmit={(event) => {
        event.preventDefault();
        sent++;
      }}
    >
      <Parts
        inside
        parts={[
          { key: "session", title: "Session", keep: true, content: <input aria-label="Session ID" name="sessionId" required /> },
          { key: "scopes", title: "Scopes", keep: true, content: <input type="checkbox" aria-label="Read" name="read" /> },
        ]}
      />
      <button type="submit">Save</button>
    </form>,
  );

  await user.click(screen.getByRole("tab", { name: "Scopes" }));
  // Base UI hides a kept panel once its closing has ended, in a later frame
  await waitFor(() => expect(screen.queryByRole("textbox", { name: "Session ID" }), "the field is on the closed tab").toBeNull());
  await user.click(screen.getByRole("button", { name: "Save" }));

  expect(sent).toBe(0);
  expect(selected(screen.getByRole("tablist"))).toBe("Session");
  expect(screen.getByRole("textbox", { name: "Session ID" })).toBeTruthy();
}));

