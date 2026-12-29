// SPDX-License-Identifier: AGPL-3.0-or-later
// The frame of the console on the three devices: moving between pages, the project, the settings and the messages.
import { cleanup, screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { describe, expect, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import { currentItem, navGroups, projectOf, rememberedProject } from "@/devices/nav";
import type { AppInfo, Device } from "@/lib/types";
import app from "./app.json";
import { dialog, openPage } from "./page";

veridgerKind("UNIT");

const info = app as unknown as AppInfo;

test("the menu of the setup mode has nothing but the driver, and an address belongs to the item with the longest path", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8581", () => {
  expect(navGroups({ ...info, console: false }).flatMap((group) => group.items.map((item) => item.key))).toEqual(["driver"]);
  const groups = navGroups({ ...info, console: true });
  // a run of the tests belongs to the tests, whichever milestone it was recorded for
  expect(currentItem(groups, "/tests/runs/1?x=1")?.key).toBe("tests");
  expect(currentItem(groups, "/tests/abc")?.key).toBe("tests");
  expect(currentItem(groups, "/")?.key).toBe("overview");
  expect(currentItem(groups, "/nowhere")).toBeUndefined();
}));

test("the project of a page comes from its list, its overview or its record, and is remembered for pages without one", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8582", () => {
  const known = { ...info, projects: { P: "Project" } };
  expect(projectOf({ app: known, errors: {}, overview: { project: "P", projects: [] } })).toBe("P");
  expect(projectOf({ app: known, projectId: "P" } as never)).toBe("P");
  expect(projectOf({ app: known, issue: { projectId: "P" } } as never)).toBe("P");
  expect(projectOf({ app: known, card: { project: "P" } } as never)).toBe("P");
  expect(projectOf({ app: known, list: [], other: { projectId: "unknown" } } as never)).toBeNull();
  expect(rememberedProject("P")).toBe("P");
  expect(rememberedProject(null)).toBe("P");
  sessionStorage.clear();
}));

describe.each<Device>(["desktop", "tablet", "phone"])("on a %s", (device) => {
  const account = async (user: Awaited<ReturnType<typeof openPage>>["user"]) => {
    if (device === "phone") await user.click(screen.getByRole("button", { name: t("nav.bottom.menu") }));
    else await user.click(screen.getByRole("button", { name: t("ui.account") }));
  };

  test("the menu leads to another page and keeps the project", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8583", async () => {
    const { user, sent } = await openPage("issues", { device });

    await user.click(screen.getByRole("link", { name: t("nav.tasks") }));

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toContain("/tasks?project=STUDIO");
  }));

  test("the list can be shown for another project", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8584", async () => {
    const { user, sent } = await openPage("issues", { device });
    const trigger = device === "phone" ? `${t("ui.switchProject")}: 스튜디오 편집기` : "스튜디오 편집기";

    await user.click(screen.getByRole("button", { name: trigger }));
    await user.click(await screen.findByRole("menuitem", { name: "결제 정산 서비스" }));

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toContain("/issues?project=PAYMENTS");
  }));

  test("the person signs out", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8585", async () => {
    const { user, sent } = await openPage("issues", { device });

    await account(user);
    if (device === "phone") await user.click(within(await dialog(t("nav.bottom.menu"))).getByRole("button", { name: t("nav.logout") }));
    else await user.click(await screen.findByRole("menuitem", { name: t("nav.logout") }));

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]).toMatchObject({ method: "POST" });
    expect(sent[0]!.url).toContain("/logout");
  }));

  test("another kind of device is asked for with the page to come back to", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8586", async () => {
    const { user, sent, answer } = await openPage("issues", { device });
    answer(() => new Promise(() => {}));

    if (device === "desktop") {
      await user.click(screen.getByRole("button", { name: t("viewMode.label") }));
    } else {
      await account(user);
      if (device === "phone") await user.click(screen.getByRole("button", { name: (name) => name.startsWith(t("viewMode.label")) }));
    }
    await user.click(await screen.findByRole("menuitem", { name: t("viewMode.phone") }));

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toContain("/ui/view-mode");
    expect(sent[0]!.form).toEqual({ mode: "phone", returnTo: "/issues?project=STUDIO" });
  }));

  test("a warning after a saved form stays until it is closed", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8587", async () => {
    const { user } = await openPage("issues", { device, props: { flashKey: "passkeys.registered", flashWarningKey: "form.storedUnreadable" } });
    const message = () => screen.getAllByRole("status").map((one) => one.textContent).join();

    expect(message()).toContain(t("passkeys.registered"));
    expect(message()).toContain(t("form.storedUnreadable"));
    await user.click(screen.getByRole("button", { name: t("common.close") }));
    expect(message()).not.toContain(t("passkeys.registered"));
  }));
});

test("a tablet opens the whole menu from its rail and closes it again", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8588", async () => {
  const { user, sent } = await openPage("issues", { device: "tablet" });

  await user.click(screen.getByRole("button", { name: t("nav.menu.open") }));
  const menu = await dialog(t("nav.bottom.menu"));
  await user.click(within(menu).getByRole("button", { name: t("nav.menu.close") }));
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  await user.click(screen.getByRole("button", { name: t("nav.menu.open") }));
  await user.click(within(await dialog(t("nav.bottom.menu"))).getByRole("link", { name: t("nav.projects") }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.url).toContain("/projects");
}));

test("no device lists the common codes in its menu, and their page still opens by its address", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8589", async () => {
  for (const device of ["desktop", "tablet", "phone"] as const) {
    const { user } = await openPage("codes", { device });
    if (device !== "desktop") await user.click(screen.getAllByRole("button", { name: t(device === "phone" ? "nav.bottom.menu" : "nav.menu.open") })[0]!);
    expect(screen.getAllByRole("link", { name: t("nav.projects") }).length).toBeGreaterThan(0);
    expect(screen.queryAllByRole("link", { name: t("nav.codes") })).toHaveLength(0);
    cleanup();
  }
}));

test("a saved message goes by itself after a while", veridgerCase("PG_LEDGER_MCP-TC-UNIT-8590", async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true });
  try {
    await openPage("issues", { props: { flashKey: "passkeys.registered" } });
    const message = () => screen.getAllByRole("status").map((one) => one.textContent).join();
    expect(message()).toContain(t("passkeys.registered"));
    await vi.advanceTimersByTimeAsync(6100);
    await waitFor(() => expect(message()).not.toContain(t("passkeys.registered")));
  } finally {
    vi.useRealTimers();
  }
}));
