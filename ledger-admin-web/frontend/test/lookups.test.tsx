// SPDX-License-Identifier: AGPL-3.0-or-later
// Looking something up: what is asked of the server, once and whole, and what stays on the screen meanwhile.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { router } from "@inertiajs/react";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, onTestFinished, test } from "vitest";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { choose, dialog, held, type Opened, openPage, openPart, sample, settled, severalFilter, withProps } from "./page";

veridgerKind("INT");

const asked = (url: string) => new URL(url, "http://console.test").searchParams;
const address = () => new URLSearchParams(location.search);
const search = () => screen.getByRole("textbox", { name: t("ui.findInList") });
const filtersButton = () => screen.getByRole("button", { name: (name) => name.startsWith(t("ui.filters")) });
const open = () => label("issueStatus", "OPEN");

async function chooseStatus(user: Opened["user"], device: string) {
  if (device !== "phone") return choose(user, severalFilter(t("common.status")), open());
  await user.click(filtersButton());
  const sheet = await dialog(t("ui.filters"));
  await choose(user, severalFilter(t("common.status"), within(sheet)), open());
  await user.click(within(sheet).getByRole("button", { name: t("ui.apply") }));
  // the closed sheet gives the focus back a moment later, which must not take it from what is typed next
  await waitFor(() => expect(document.activeElement).toBe(filtersButton()));
}

test.each(["desktop", "tablet", "phone"] as const)("a filter chosen before the answer to another one keeps that one on a %s", veridgerCase("PG_LEDGER_MCP-TC-INT-10797", async (device) => {
  const { user, sent, answer } = await openPage("issues", { device });
  const slow = held();
  answer(() => slow.reply);

  await chooseStatus(user, device);
  await waitFor(() => expect(sent).toHaveLength(1));
  await user.type(search(), "crash{Enter}");

  await waitFor(() => expect(sent).toHaveLength(2));
  expect(asked(sent[1]!.url).getAll("status")).toEqual(["OPEN"]);
  expect(asked(sent[1]!.url).get("q")).toBe("crash");
}));

test("a filter chosen after a failed request starts from what the page shows", veridgerCase("PG_LEDGER_MCP-TC-INT-10798", async () => {
  onTestFinished(router.on("networkError", () => false));
  const { user, sent, answer } = await openPage("issues");
  answer(() => Promise.reject(new Error("connection lost")));

  await chooseStatus(user, "desktop");
  await screen.findByRole("alert");
  await settled();
  await user.type(search(), "crash{Enter}");

  await waitFor(() => expect(sent).toHaveLength(2));
  expect(asked(sent[1]!.url).getAll("status")).toEqual([]);
}));

test.each(["desktop", "tablet"] as const)("the ticks of a list of choices are shown at once and asked for when it closes, on a %s", veridgerCase("PG_LEDGER_MCP-TC-INT-10799", async (device) => {
  const page = await sample("issues");
  const { user, sent, answer } = await openPage(page, { device });
  const both = ["OPEN", "VERIFIED"];
  answer(() => ({ page: withProps(page, { filter: { ...(page.props.filter as object), status: both } }) }));
  const pill = () => severalFilter(t("common.status"));
  const box = (value: string) => screen.getByRole("menuitemcheckbox", { name: label("issueStatus", value) });

  await user.click(pill());
  await screen.findByRole("menu");
  for (const value of both) await user.click(box(value));
  expect(both.map((value) => box(value).getAttribute("aria-checked"))).toEqual(["true", "true"]);
  expect(sent).toHaveLength(0);
  await user.keyboard("{Escape}");
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(asked(sent[0]!.url).getAll("status")).toEqual(both);
  await settled();

  // ticked off and on again: nothing changed
  await choose(user, pill(), label("issueStatus", "OPEN"), label("issueStatus", "OPEN"));
  expect(sent).toHaveLength(1);
}));

test.each(["desktop", "tablet", "phone"] as const)("an apply without a change and a search for the same words send nothing on a %s", veridgerCase("PG_LEDGER_MCP-TC-INT-10800", async (device) => {
  const page = await sample("issues");
  const narrowed = withProps(page, {
    filter: { ...(page.props.filter as object), q: "claude", status: ["OPEN"] },
    dates: { ...(page.props.dates as object), dateFrom: "2026-01-01", dateField: "created" },
  });
  const { user, sent } = await openPage(narrowed, { device });

  await user.type(search(), "{Enter}");
  if (device === "phone") {
    await user.click(filtersButton());
    await user.click(within(await dialog(t("ui.filters"))).getByRole("button", { name: t("ui.apply") }));
  } else {
    await user.click(screen.getByRole("button", { name: /^2026-01-01/ }));
    await user.click(within(await screen.findByRole("dialog", { name: t("dates.range") })).getByRole("button", { name: t("ui.apply") }));
  }
  expect(sent).toHaveLength(0);
}));

test.each(["desktop", "tablet", "phone"] as const)("the permissions of the grants keep a filter on its way, and an apply without a change sends nothing, on a %s", veridgerCase("PG_LEDGER_MCP-TC-INT-10801", async (device) => {
  const { user, sent, answer } = await openPage("grants", { device });
  const slow = held();
  answer(() => slow.reply);
  const button = () => screen.getByRole("button", { name: (name) => name.startsWith(t("grants.filter.scope")) });
  const scope = async () => {
    await user.click(button());
    return dialog(t("grants.filter.scope"));
  };

  await user.click(within(await scope()).getByRole("button", { name: t("ui.apply") }));
  expect(sent).toHaveLength(0);
  await waitFor(() => expect(document.activeElement).toBe(button()));
  await user.type(screen.getByRole("textbox", { name: t("grants.filter.session") }), "claude{Enter}");
  await waitFor(() => expect(sent).toHaveLength(1));
  const box = await scope();
  await user.click(within(box).getAllByRole("checkbox")[0]!);
  await user.click(within(box).getByRole("button", { name: t("ui.apply") }));

  await waitFor(() => expect(sent).toHaveLength(2));
  expect(asked(sent[1]!.url).get("q")).toBe("claude");
  expect(asked(sent[1]!.url).get("scope")).toBeTruthy();
}));

test.each(["desktop", "tablet", "phone"] as const)("another tab of the project rules is shown without asking the server, with its address, on a %s", veridgerCase("PG_LEDGER_MCP-TC-INT-10802", async (device) => {
  const { user, sent } = await openPage("rules", { device });
  const tab = () => screen.getByRole("link", { name: (name) => name.startsWith(t("rules.tab.proposalsName")) });

  await user.click(tab());

  await waitFor(() => expect(tab().getAttribute("aria-current")).toBe("page"));
  expect(address().get("tab")).toBe("proposals");
  expect(tab().getAttribute("href")).toBe("/projects/STUDIO/rules?tab=proposals");
  expect(sent).toHaveLength(0);
}));

test("a tab of the rules of a page with a refusal is asked from the server, so that the refusal is not told on it", veridgerCase("PG_LEDGER_MCP-TC-INT-10803", async () => {
  const { user, sent } = await openPage("rules", { props: { formErrorDetail: "Changed meanwhile." } });

  await user.click(screen.getByRole("link", { name: (name) => name.startsWith(t("rules.tab.revisions")) }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(asked(sent[0]!.url).get("tab")).toBe("revisions");
}));

test.each(["desktop", "tablet", "phone"] as const)("a count of the coverage keeps the kind that is open on a %s", veridgerCase("PG_LEDGER_MCP-TC-INT-10804", async (device) => {
  // the whole list, which the sample shortens to one kind
  const page = await sample("coverage");
  const { kinds } = page.props.coverage as { kinds: { rows: { kind: string; id: string }[] }[] };
  const { user, sent } = await openPage(page, { device, props: { rows: kinds.flatMap((of) => of.rows.map(({ kind, id }) => ({ kind, id }))) } });
  const part = await openPart(user, label("entity", "task"));

  await user.click(within(part).getByRole("link", { name: (name) => name.startsWith(label("coverageStanding", "NO_CASE")) }));
  await waitFor(() => expect(sent).toHaveLength(1));
  await settled();

  expect(screen.getByRole("tab", { name: new RegExp(`^${label("entity", "task")}`) }).getAttribute("aria-selected")).toBe("true");
}));

test.each(["desktop", "tablet"] as const)("a chip of the overview keeps the focus on a %s", veridgerCase("PG_LEDGER_MCP-TC-INT-10805", async (device) => {
  const { user, sent } = await openPage("overview", { device });
  const chip = () => screen.getByRole("link", { name: (name) => name.startsWith(label("attention", "DONE_NOT_VERIFIED")) && /\d\+?$/.test(name) });

  await user.click(chip());
  await waitFor(() => expect(sent).toHaveLength(1));
  await settled();

  expect(document.activeElement).toBe(chip());
}));

test.each(["desktop", "tablet", "phone"] as const)("a count of a test run keeps the focus on a %s", veridgerCase("PG_LEDGER_MCP-TC-INT-10806", async (device) => {
  const { user, sent } = await openPage("test-run", { device });
  const count = () => within(screen.getByRole("region", { name: t("tests.runs.counts") })).getByRole("link", { name: (name) => name.startsWith(label("testOutcome", "PASS")) });

  await user.click(count());
  await waitFor(() => expect(sent).toHaveLength(1));
  await settled();

  expect(document.activeElement).toBe(count());
}));

test("the order and the pages of a list keep a filter on its way, while a second press on the next page stays on it", veridgerCase("PG_LEDGER_MCP-TC-INT-10807", async () => {
  const { user, sent, answer } = await openPage("issues");
  const slow = held();
  answer(() => slow.reply);
  const next = () => screen.getByRole("link", { name: t("paging.next") });
  const nextPage = asked(next().getAttribute("href")!).get("cursor");
  expect(nextPage).toBeTruthy();

  await user.click(next());
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(asked(next().getAttribute("href")!).get("cursor")).toBe(nextPage);

  await user.type(search(), "crash{Enter}");
  await waitFor(() => expect(sent).toHaveLength(2));
  expect(asked(next().getAttribute("href")!).get("q")).toBe("crash");
  expect(asked(next().getAttribute("href")!).get("cursor")).toBeNull();

  await user.click(screen.getByRole("link", { name: t("col.createdShort") }));
  await waitFor(() => expect(sent).toHaveLength(3));
  expect(asked(sent[2]!.url).get("q")).toBe("crash");
  expect(asked(sent[2]!.url).get("sort")).toBe("created");
}));
