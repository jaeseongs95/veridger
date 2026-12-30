// SPDX-License-Identifier: AGPL-3.0-or-later
// What asking the server for a page or a part of one promises: the screen stays until the answer, and a failure is told.
import { router } from "@inertiajs/react";
import { act, screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test, vi } from "vitest";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { choose, dialog, held, type Opened, openPage, type PageData, sample, severalFilter, withProps } from "./page";

veridgerKind("CLI");

const pause = (milliseconds: number) => new Promise((resolve) => setTimeout(resolve, milliseconds));

const address = () => location.pathname + location.search;

/** The link of the menu of the console with this name. */
const menuLink = (name: string) => within(screen.getByRole("navigation", { name: t("nav.label") })).getByRole("link", { name });

interface Issue {
  id: string;
  title: string;
}

/** The list of issues with only its first one, as a filter would leave it. */
async function filtered(filter: Record<string, string>, url: string): Promise<{ all: PageData; one: PageData; items: Issue[] }> {
  const all = await sample("issues");
  const page = all.props.page as { items: Issue[] };
  const one = { ...withProps(all, { filter: { ...(all.props.filter as object), ...filter }, page: { ...page, items: page.items.slice(0, 1), matchingCount: 1 } }), url };
  return { all, one, items: page.items };
}

/** The overview with its first attention kind chosen. */
async function chosen(kind: string): Promise<PageData> {
  const page = await sample("overview");
  return { ...withProps(page, { selectedAttentionKind: kind }), url: `/?project=STUDIO&attentionKind=${kind}` };
}

const chip = (kind: string) => screen.getByRole("link", { name: (name) => name.startsWith(label("attention", kind)) && /\d\+?$/.test(name) });

/** Uses the chip of an attention kind; while its rows are asked for, neither the chip nor the address changes. */
async function chooseAndWait(user: Opened["user"], sent: Opened["sent"], kind: string) {
  const shown = address();
  await user.click(chip(kind));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(chip(kind).getAttribute("aria-current")).toBeNull();
  expect(address()).toBe(shown);
}

test(
  "a link used while a write is being sent says that it waits for the write, and the address stays",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1547", async () => {
    const { user, sent, answer } = await openPage("attachments");
    const write = held();
    answer(() => write.reply);
    const shown = address();

    await user.click(screen.getByRole("button", { name: t("attachments.limit.save") }));
    await waitFor(() => expect(sent).toHaveLength(1));
    await user.click(menuLink(t("nav.issues")));

    expect(sent).toHaveLength(1);
    expect(address()).toBe(shown);
    expect(await screen.findByText(t("navigation.writePending"))).toBeTruthy();
  }),
);

test(
  "a page that cannot be loaded says so and keeps the page that was shown",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1553", async () => {
    const off = router.on("networkError", () => false);
    const { user, answer } = await openPage("issues");
    answer(() => Promise.reject(new Error("connection lost")));

    await user.click(menuLink(t("nav.tasks")));

    expect(screen.getByRole("heading", { level: 1, name: t("nav.issues") })).toBeTruthy();
    expect((await screen.findByRole("alert")).textContent).toContain(t("navigation.loadFailed"));
    off();
  }),
);

test(
  "when the rows of an attention kind cannot be loaded, the chips and the address stay and the reader is told",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1523", async () => {
    const off = router.on("networkError", () => false);
    const { user, sent, answer } = await openPage("overview");
    answer(() => Promise.reject(new Error("connection lost")));

    await chooseAndWait(user, sent, "DONE_NOT_VERIFIED");
    expect((await screen.findByRole("alert")).textContent).toContain(t("navigation.loadFailed"));
    off();
  }),
);

test(
  "the chip and the address follow an attention kind only once its rows are there",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1524", async () => {
    const answered = await chosen("DONE_NOT_VERIFIED");
    const { user, sent, answer } = await openPage("overview");
    const rows = held();
    answer(() => rows.reply);

    await chooseAndWait(user, sent, "DONE_NOT_VERIFIED");

    rows.release({ page: answered });
    await waitFor(() => expect(chip("DONE_NOT_VERIFIED").getAttribute("aria-current")).toBe("true"));
    expect(address()).toContain("attentionKind=DONE_NOT_VERIFIED");
  }),
);

test(
  "an attention kind that a later click replaced changes nothing and raises no error",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1525", async () => {
    const first = await chosen("DONE_NOT_VERIFIED");
    const second = await chosen("RESOLVED_WITHOUT_DELIVERABLE");
    const errors = vi.spyOn(console, "error");
    const { user, answer } = await openPage("overview");
    const replaced = held();
    const kept = held();
    answer((request) => (request.url.includes("DONE_NOT_VERIFIED") ? replaced.reply : kept.reply));

    await user.click(chip("DONE_NOT_VERIFIED"));
    await user.click(chip("RESOLVED_WITHOUT_DELIVERABLE"));
    kept.release({ page: second });
    await waitFor(() => expect(chip("RESOLVED_WITHOUT_DELIVERABLE").getAttribute("aria-current")).toBe("true"));
    replaced.release({ page: first });
    await pause(50);

    expect(chip("RESOLVED_WITHOUT_DELIVERABLE").getAttribute("aria-current")).toBe("true");
    expect(chip("DONE_NOT_VERIFIED").getAttribute("aria-current")).toBeNull();
    expect(address()).toContain("attentionKind=RESOLVED_WITHOUT_DELIVERABLE");
    expect(errors).not.toHaveBeenCalled();
    errors.mockRestore();
  }),
);

test(
  "an answer that comes after that of a later request changes nothing",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1693", async () => {
    const earlier = await filtered({ status: "OPEN" }, "/issues?project=STUDIO&status=OPEN");
    const later = await filtered({ status: "VERIFIED" }, "/issues?project=STUDIO&status=VERIFIED");
    const { user, sent, answer } = await openPage(earlier.all);
    const slow = held();
    answer((request) => (request.url.includes("status=VERIFIED") ? { page: later.one } : slow.reply));
    const status = () => severalFilter(t("common.status"));
    const chosen = (value: string) => `${t("common.status")}: ${label("issueStatus", value)}`;

    await choose(user, status(), label("issueStatus", "OPEN"));
    await waitFor(() => expect(sent).toHaveLength(1));
    // the first status is taken off before the other is chosen, so that the later request asks for that one only
    await choose(user, status(), label("issueStatus", "OPEN"), label("issueStatus", "VERIFIED"));
    await waitFor(() => expect(address()).toContain("status=VERIFIED"));
    slow.release({ page: earlier.one });
    await pause(50);

    expect(status().textContent).toBe(chosen("VERIFIED"));
    expect(address()).toContain("status=VERIFIED");
    expect(address()).not.toContain("status=OPEN");
  }),
);

test(
  "in the phone shell an attention chip and the link that shows the whole queue ask for the page of their address",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1626", async () => {
    const answered = await chosen("DONE_NOT_VERIFIED");
    const { user, sent, answer } = await openPage("overview", { device: "phone" });
    answer(() => ({ page: answered }));

    await user.click(chip("DONE_NOT_VERIFIED"));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toContain("attentionKind=DONE_NOT_VERIFIED");

    await user.click(await screen.findByRole("link", { name: (name) => name.startsWith(t("overview.attention.all")) }));
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1]!.url).toContain("project=STUDIO");
    expect(sent[1]!.url).not.toContain("attentionKind");
  }),
);

test(
  "choosing in the filter sheet of a phone sends nothing until it is applied",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1545", async () => {
    const { user, sent } = await openPage("issues", { device: "phone" });

    await user.click(screen.getByRole("button", { name: (name) => name.startsWith(t("ui.filters")) }));
    const sheet = await dialog(t("ui.filters"));
    const status = severalFilter(t("common.status"), within(sheet));
    await choose(user, status, label("issueStatus", "OPEN"));
    await choose(user, status, label("issueStatus", "OPEN"), label("issueStatus", "VERIFIED"));
    expect(sent).toHaveLength(0);
    await user.click(within(sheet).getByRole("button", { name: t("ui.apply") }));

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toContain("status=VERIFIED");
    expect(sent[0]!.url).not.toContain("status=OPEN");
    expect(sent[0]!.url).toContain("project=STUDIO");
  }),
);

test(
  "a filter applied in the sheet of a phone is told above the list too",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1557", async () => {
    const answered = await filtered({ status: "OPEN" }, "/issues?project=STUDIO&status=OPEN");
    const { user, answer } = await openPage(answered.all, { device: "phone" });
    answer(() => ({ page: answered.one }));
    const filters = () => screen.getByRole("button", { name: (name) => name.startsWith(t("ui.filters")) });

    await user.click(filters());
    const sheet = await dialog(t("ui.filters"));
    await choose(user, severalFilter(t("common.status"), within(sheet)), label("issueStatus", "OPEN"));
    await user.click(within(sheet).getByRole("button", { name: t("ui.apply") }));

    expect(await screen.findByText(`${t("common.status")}: ${label("issueStatus", "OPEN")}`)).toBeTruthy();
    expect(filters().textContent).toContain("1");
    expect(screen.getByRole("button", { name: t("common.resetFilters") })).toBeTruthy();
  }),
);

test(
  "a filter keeps the old rows until the answer is there, and keeps what is typed beside it and the focus",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1691", async () => {
    const all = await sample("history");
    const page = all.props.page as { items: { id: number }[] };
    const one = { ...withProps(all, { filter: { ...(all.props.filter as object), authorId: "claude", entityId: "STUDIO-T-0003" }, page: { ...page, items: page.items.slice(0, 1), matchingCount: 1 } }), url: "/history?project=STUDIO&authorId=claude&entityId=STUDIO-T-0003" };
    const last = `#${page.items[2]!.id}`;
    // the author is chosen by name; a choice that narrows the list stands beside the field of the record
    const { user, sent, answer } = await openPage(withProps(all, { filter: { ...(all.props.filter as object), authorId: "claude" } }));
    const rows = held();
    answer(() => rows.reply);
    const owner = severalFilter(t("history.author"));
    const task = screen.getByRole<HTMLInputElement>("textbox", { name: t("history.entityId") });
    expect(owner.textContent).toBe(`${t("history.author")}: claude`);

    await user.type(task, "STUDIO-T-0003{Enter}");
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(screen.getByRole("table").textContent).toContain(last);

    rows.release({ page: one });
    await waitFor(() => expect(screen.getByRole("table").textContent).not.toContain(last));
    expect(owner.isConnected).toBe(true);
    expect(owner.textContent).toBe(`${t("history.author")}: claude`);
    expect(document.activeElement).toBe(task);
    expect(task.selectionStart).toBe("STUDIO-T-0003".length);
  }),
);

test(
  "a bar shows while a page is awaited, a screen reader is told of it, and both go with the answer",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1694", async () => {
    const tasks = await sample("tasks");
    const { user, answer } = await openPage("issues");
    const page = held();
    answer(() => page.reply);

    await user.click(menuLink(t("nav.tasks")));
    await waitFor(() => expect(document.getElementById("nprogress")).not.toBeNull(), { timeout: 2000 });
    // the words for a screen reader have a timer of their own with the same wait as the bar, so they may come one render later
    await waitFor(() => expect(screen.queryByText(t("navigation.loading"))).not.toBeNull(), { timeout: 2000 });

    page.release({ page: tasks });
    await waitFor(() => expect(document.getElementById("nprogress")).toBeNull(), { timeout: 3000 });
    expect(screen.queryByText(t("navigation.loading"))).toBeNull();
  }),
);

test(
  "a session that ended is told where the data was asked for, and what was shown, typed and the address stay",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1695", async () => {
    const signIn = await sample("login");
    const { user, sent, answer } = await openPage("issues");
    answer(() => ({ page: signIn }));
    const task = screen.getByRole<HTMLInputElement>("textbox", { name: t("ui.findInList") });
    await user.type(task, "STUDIO-T");
    const shown = address();

    await choose(user, severalFilter(t("common.status")), label("issueStatus", "OPEN"));
    await waitFor(() => expect(sent).toHaveLength(1));

    expect((await screen.findByRole("alert")).textContent).toContain(t("navigation.sessionExpired"));
    expect(task.isConnected).toBe(true);
    expect(task.value).toBe("STUDIO-T");
    expect(address()).toBe(shown);
  }),
);

test(
  "a part asked for after the session ended is not shown as a result: the end of the session is told and what is typed stays",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1707", async () => {
    const asked = vi.spyOn(globalThis, "fetch").mockImplementation(() => {
      const answer = new Response("<!DOCTYPE html><title>Sign in</title>", { headers: { "content-type": "text/html" } });
      Object.defineProperties(answer, { redirected: { value: true }, url: { value: `${location.origin}/login` } });
      return Promise.resolve(answer);
    });
    const logged = vi.spyOn(console, "error").mockImplementation(() => {});
    const { user } = await openPage("ms-tasks");
    const start = t("milestones.linkExisting", "").replace("…", "").trim();
    await user.click(screen.getByRole("button", { name: (name) => name.startsWith(start) }));
    const finder = await dialog();
    const search = within(finder).getByRole<HTMLInputElement>("searchbox");
    const shown = address();

    await user.type(search, "abc");
    await waitFor(() => expect(asked).toHaveBeenCalled());

    expect((await within(finder).findByRole("alert")).textContent).toContain(t("navigation.sessionExpired"));
    expect(within(finder).queryByRole("radio")).toBeNull();
    expect(search.value).toBe("abc");
    expect(address()).toBe(shown);
    asked.mockRestore();
    logged.mockRestore();
  }),
);

test(
  "the page of another record starts anew, while a refused write on the same record keeps its dialog",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1711", async () => {
    const page = await sample("issue");
    const { user, answer } = await openPage(page);
    answer(() => ({ status: 400, page: withProps(page, { formErrorDetail: "Refused." }) }));
    await user.click(screen.getByRole("button", { name: t("status.openSheet") }));
    const change = await dialog(t("status.title"));
    await user.selectOptions(within(change).getByRole("combobox", { name: t("status.to") }), "OPEN");
    await user.click(within(change).getByRole("button", { name: t("status.submit") }));
    await within(change).findByText("Refused.");
    expect(within(change).getByRole<HTMLSelectElement>("combobox", { name: t("status.to") }).value).toBe("OPEN");

    const issue = page.props.issue as object;
    const other = { ...withProps(page, { issue: { ...issue, id: "STUDIO-I-0099", title: "Another record" } }), url: "/issues/STUDIO-I-0099" };
    answer(() => ({ page: other }));
    act(() => router.visit("/issues/STUDIO-I-0099"));

    await screen.findByRole("heading", { name: "Another record" });
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
  }),
);

test(
  "the back button of the error page does not lead to a page of another site",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1556", async () => {
    Object.defineProperty(document, "referrer", { configurable: true, value: "https://elsewhere.example/" });
    window.history.pushState(null, "", "/elsewhere");
    const back = vi.spyOn(window.history, "back").mockImplementation(() => {});
    await openPage("error-404");

    // the page before was another site, so no way back is offered at all
    expect(screen.queryByRole("button", { name: t("common.back") })).toBeNull();
    expect(back).not.toHaveBeenCalled();
    expect(screen.getByRole("link", { name: t("error.page.home") }).getAttribute("href")).toBe("/");
    back.mockRestore();
    Reflect.deleteProperty(document, "referrer");
  }),
);

test(
  "the menu stays where it was scrolled on the way into the passkeys and out again",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1730", async () => {
    const { user, answer } = await openPage("passkeys");
    const menu = () => screen.getByRole("navigation", { name: t("nav.label") });
    const first = menu();
    first.scrollTop = 120;

    const driver = await sample("driver");
    answer(() => ({ page: driver }));
    await user.click(menuLink(t("nav.driver")));
    await waitFor(() => expect(location.pathname).toBe(new URL(driver.url, location.origin).pathname));
    expect(menu()).toBe(first);

    const passkeys = await sample("passkeys");
    answer(() => ({ page: passkeys }));
    await user.click(menuLink(t("nav.passkeys")));
    await waitFor(() => expect(location.pathname).toBe(new URL(passkeys.url, location.origin).pathname));
    expect(menu()).toBe(first);
    expect(first.scrollTop).toBe(120);
  }),
);
