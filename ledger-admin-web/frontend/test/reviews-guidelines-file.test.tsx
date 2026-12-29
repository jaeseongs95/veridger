// SPDX-License-Identifier: AGPL-3.0-or-later
// The review guidelines taken from a file.
import { fireEvent, screen, waitFor } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { openPage } from "./page";

veridgerKind("UI");

test(
  "the owner takes the text of a UTF-8 file into the box and sends it with the form; a file that is not UTF-8 or too long leaves the box as it was and says why",
  veridgerCase("PG_LEDGER_MCP-TC-UI-0157", async () => {
    const { user, sent } = await openPage("review-guidelines", { props: { maxLength: 40 } });
    await user.click(screen.getByRole("button", { name: "Edit" }));
    const input = screen.getByLabelText("Take the text of a file") as HTMLInputElement;
    const box = () => screen.getByRole("textbox", { name: "Guidelines (Markdown)" }) as HTMLTextAreaElement;
    const pick = (content: string | number[]) => {
      const bytes = typeof content === "string" ? new TextEncoder().encode(content) : new Uint8Array(content);
      const file = new File([bytes], "guidelines.md", { type: "text/markdown" });
      Object.defineProperty(file, "arrayBuffer", { value: () => Promise.resolve(bytes.slice().buffer) });
      Object.defineProperty(input, "files", { value: [file], configurable: true });
      fireEvent.change(input);
    };
    const why = () => (input.getAttribute("aria-describedby") ?? "").split(" ").map((id) => document.getElementById(id)?.textContent ?? "").join(" ");
    const taken = "# 검수 지침\n증거를 직접 연다.\n";

    pick(taken);
    await waitFor(() => expect(box().value).toBe(taken));
    expect(input.getAttribute("aria-invalid")).toBeNull();

    pick([0x23, 0x20, 0xff, 0xfe, 0x41]);
    await waitFor(() => expect(why()).toContain("The file is not UTF-8 text"));
    expect(box().value).toBe(taken);
    expect(document.activeElement).toBe(input);
    expect(screen.queryByRole("alert")).toBeNull();

    pick("x".repeat(41));
    await waitFor(() => expect(why()).toContain("The file has more than 40 characters"));
    expect(box().value).toBe(taken);
    expect(document.activeElement).toBe(input);

    await user.click(screen.getByRole("button", { name: "Save guidelines" }));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]).toMatchObject({ url: "/reviews/guidelines", form: { guidelines: taken } });

    // as long as the box allows once each CRLF is one line break
    await user.click(await screen.findByRole("button", { name: "Edit" }));
    const field = screen.getByLabelText("Take the text of a file") as HTMLInputElement;
    Object.defineProperty(field, "files", { value: [Object.assign(new File([], "crlf.md"), { arrayBuffer: () => Promise.resolve(new TextEncoder().encode("a\r\n".repeat(20)).slice().buffer) })], configurable: true });
    fireEvent.change(field);
    await waitFor(() => expect(box().value).toBe("a\n".repeat(20)));
    expect(field.getAttribute("aria-invalid")).toBeNull();
  }),
);
