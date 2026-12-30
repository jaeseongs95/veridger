// SPDX-License-Identifier: AGPL-3.0-or-later
// A long list shown a page at a time on the screen itself.
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test, vi } from "vitest";
import { kit } from "@/devices/desktop/kit";
import { KitContext } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { useFew } from "@/ui/more";

veridgerKind("UNIT");

function Numbers({ count }: { count: number }) {
  const { shown, more } = useFew(Array.from({ length: count }, (_, index) => index + 1), 10);
  return (
    <section aria-label="numbers">
      <ul>
        {shown.map((one) => (
          <li key={one}>{`number ${one}`}</li>
        ))}
      </ul>
      {more}
    </section>
  );
}

test("a list is shown whole up to two rows more than a page, and a turned page starts at the list only when it went out of sight above", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8614", async () => {
  const user = userEvent.setup({ delay: null });
  const view = render(<Numbers count={12} />, { wrapper: ({ children }) => <KitContext value={kit}>{children}</KitContext> });
  expect(screen.getAllByRole("listitem")).toHaveLength(12);
  expect(screen.queryByRole("navigation")).toBeNull();

  view.rerender(<Numbers count={25} />);
  expect(screen.getAllByRole("listitem")).toHaveLength(10);
  const list = screen.getByRole("region", { name: "numbers" });
  const scrolled = vi.spyOn(list, "scrollIntoView");
  const top = vi.spyOn(list, "getBoundingClientRect");

  // the list is still in sight: the page stays where it is
  top.mockReturnValue({ top: 40 } as DOMRect);
  await user.click(screen.getByRole("button", { name: t("paging.next") }));
  expect(screen.getByText("number 11")).toBeTruthy();
  await new Promise((done) => requestAnimationFrame(() => done(null)));
  expect(scrolled).not.toHaveBeenCalled();

  // the list went up out of sight while the reader came to the pager: the next page starts at its first row
  top.mockReturnValue({ top: -300 } as DOMRect);
  await user.click(screen.getByRole("button", { name: t("paging.next") }));
  expect(screen.getByText("number 21")).toBeTruthy();
  await waitFor(() => expect(scrolled).toHaveBeenCalledWith({ block: "start" }));
}));
