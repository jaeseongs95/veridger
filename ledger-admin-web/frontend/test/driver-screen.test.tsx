// SPDX-License-Identifier: AGPL-3.0-or-later
// /driver: the registered driver, the one in use and the registration of another.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, test } from "vitest";
import { dialog, openPage, sample, settled } from "./page";

veridgerKind("UNIT");

const registered = {
  jar: "/etc/veridger/drivers/next.jar",
  className: "org.example.Driver",
  sha256: "a".repeat(64),
  registeredAt: "2026-12-29T02:00:00Z",
};

test(
  "the driver that is registered and in use is one card with its copy of the SHA-256",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8480", async () => {
    await openPage("driver");
    expect(screen.getByRole("heading", { level: 1, name: "JDBC driver" })).toBeDefined();
    expect(screen.getByText("In use")).toBeDefined();
    expect(screen.getByText("org.postgresql.Driver")).toBeDefined();
    expect(screen.getByRole("button", { name: "Copy SHA-256 for active driver (org.postgresql.Driver)" })).toBeDefined();
  }),
);

test(
  "another registered driver stands beside the one in use and asks for a restart, after a registration it says so",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8481", async () => {
    await openPage("driver", { props: { registered, restartRequired: true, justRegistered: true } });
    expect(screen.getByRole("heading", { name: "Registered driver" })).toBeDefined();
    expect(screen.getByRole("heading", { name: "Driver in use" })).toBeDefined();
    expect(screen.getByRole("button", { name: "Copy SHA-256 for registered driver (org.example.Driver)" })).toBeDefined();
    expect(screen.getByText("The driver is registered. It takes effect after the next start.")).toBeDefined();
    expect(screen.getByText(/differs from the one in use/)).toBeDefined();
  }),
);

test(
  "without a driver both places say that there is none, and the setup mode says so",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8482", async () => {
    await openPage("driver", {
      props: { registered: null, effective: { jar: null, className: null, sha256: null } },
      app: { console: false },
    });
    expect(screen.getByText("No driver is registered.")).toBeDefined();
    expect(screen.getByText("No driver is in use.")).toBeDefined();
  }),
);

test.each(["desktop", "tablet", "phone"] as const)(
  "a driver is registered in a dialog on a %s and a refusal keeps it open with what was typed",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8483", async (device) => {
    const data = await sample("driver");
    const page = await openPage(data, { device });
    await page.user.click(screen.getByRole("button", { name: "Register a driver" }));
    const open = await dialog("Register a driver");
    const jar = within(open).getByRole<HTMLInputElement>("textbox", { name: "Absolute path of the driver jar" });
    await page.user.type(jar, "/tmp/missing.jar");
    await page.user.type(within(open).getByRole("textbox", { name: "Driver class (java.sql.Driver)" }), "org.example.Driver");
    page.answer(() => ({
      status: 400,
      page: { ...data, props: { ...data.props, formErrorDetail: "the jar or the class cannot be used for a driver" } },
    }));

  await page.user.click(within(open).getByRole("button", { name: "Register" }));

    expect(page.sent.at(-1)).toMatchObject({
      method: "POST",
      url: expect.stringMatching(/\/driver$/),
      form: { jar: "/tmp/missing.jar", className: "org.example.Driver" },
    });
    expect(within(open).getByRole("alert").textContent).toContain("cannot be used for a driver");
    expect(jar.value).toBe("/tmp/missing.jar");

  await settled();
  page.answer(() => ({ page: { ...data, url: "/driver?registered", props: { ...data.props, justRegistered: true } } }));
  await page.user.click(within(open).getByRole("button", { name: "Register" }));
  expect(await screen.findByText("The driver is registered. It takes effect after the next start.")).toBeDefined();
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
}));
