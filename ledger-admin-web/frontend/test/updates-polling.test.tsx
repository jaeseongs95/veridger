// SPDX-License-Identifier: AGPL-3.0-or-later
// The status of a staged update on /updates: how often it is asked, what is told, and when the page loads anew.
import { router } from "@inertiajs/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { act, screen, waitFor } from "@testing-library/react";
import { afterEach, expect, test, vi } from "vitest";
import { dialog, type Opened, openPage, sample } from "./page";

veridgerKind("CLI");

const realLocation = Object.getOwnPropertyDescriptor(globalThis, "location")!;

afterEach(() => {
  Object.defineProperty(globalThis, "location", realLocation);
  vi.restoreAllMocks();
});

const HELP = "Downloading and verifying the release in the background. This page refreshes automatically.";
const RESTARTING = "Services are restarting. Waiting for the admin web to come back online…";
const unread = (status: number) =>
  `The update status could not be read (HTTP ${status}). Trying again less often; you can also load the page again.`;

/** The waits that the page asked for before its next question, and the question itself, which the test sends. */
function polls() {
  const waits: number[] = [];
  let next: (() => Promise<unknown>) | null = null;
  // every other timer of the page runs as it does; this is read to hand them on, no wait of the test
  const real = (Reflect.get(window, "setTimeout") as typeof window.setTimeout).bind(window);
  vi.spyOn(window, "setTimeout").mockImplementation(((handler: TimerHandler, delay?: number, ...args: unknown[]) => {
    if (typeof handler === "function" && handler.name === "poll") {
      waits.push(delay ?? 0);
      next = handler as () => Promise<unknown>;
      return -1;
    }
    return real(handler, delay, ...args);
  }) as typeof window.setTimeout);
  return {
    waits,
    ask: () => act(async () => void (await next!())),
    /** The question by itself, for one whose answer the test holds while something else happens. */
    run: () => next!(),
  };
}

async function openStaging(state = "STAGING"): Promise<Opened> {
  const data = await sample("updates");
  const update = data.props.update as Record<string, unknown>;
  return openPage(data, {
    props: { update: { ...update, currentVersion: "15.0.2", queueStatus: { state, targetVersion: "15.0.3", updatedAt: "", detail: "" } } },
  });
}

/** Takes the place of `location` so that a reload is seen and does nothing; called after the page is open. */
function watchReload() {
  const reload = vi.fn();
  const present = window.location;
  Object.defineProperty(globalThis, "location", {
    configurable: true,
    value: { href: present.href, origin: present.origin, pathname: present.pathname, search: present.search, hash: present.hash, toString: () => present.href, reload },
  });
  return reload;
}

const answered = (status: number, body: string) => () => Promise.resolve(new Response(body, { status }));
const good = answered(200, JSON.stringify({ state: "STAGING", currentVersion: "15.0.2" }));

test(
  "a 5xx answer is told as a restart of the services and a changed state loads the page again",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1323", async () => {
    const timer = polls();
    const fetched = vi.spyOn(globalThis, "fetch");
    await openStaging();
    const reload = watchReload();
    expect(screen.getByText(HELP)).toBeDefined();

    fetched.mockImplementationOnce(answered(503, "{}"));
    await timer.ask();
    expect(screen.getByText(RESTARTING)).toBeDefined();
    expect(reload).not.toHaveBeenCalled();

    fetched.mockImplementationOnce(answered(200, JSON.stringify({ state: "PENDING", currentVersion: "15.0.2" })));
    await timer.ask();
    expect(reload).toHaveBeenCalledTimes(1);
    expect(fetched).toHaveBeenCalledTimes(2);
  }),
);

test(
  "an expired sign-in ends the questions and loads the page again",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1324", async () => {
    for (const status of [401, 403]) {
      const timer = polls();
      const fetched = vi.spyOn(globalThis, "fetch").mockImplementation(answered(status, "{}"));
      await openStaging();
      const reload = watchReload();

      await timer.ask();

      expect(reload, `status ${status}`).toHaveBeenCalledTimes(1);
      expect(fetched, `status ${status}`).toHaveBeenCalledTimes(1);
      expect(timer.waits, `status ${status}`).toEqual([2000]);
      Object.defineProperty(globalThis, "location", realLocation);
      vi.restoreAllMocks();
    }
  }),
);

test(
  "every refused or unreadable answer is asked again less often and told, and a good answer brings the pace and the text back",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1573", async () => {
    const cases: [number, string, string][] = [
      [400, "{}", unread(400)],
      [404, "{}", unread(404)],
      [429, "{}", unread(429)],
      [500, "{}", RESTARTING],
      [200, "<html lang=\"en\"></html>", unread(200)],
      [200, "{}", unread(200)],
      [200, "null", unread(200)],
    ];
    for (const [status, body, told] of cases) {
      const name = `${status} ${body}`;
      const timer = polls();
      const fetched = vi.spyOn(globalThis, "fetch");
      await openStaging();
      const reload = watchReload();
      const refused = answered(status, body);

      for (let asked = 1; asked <= 5; asked++) {
        fetched.mockImplementationOnce(refused);
        await timer.ask();
        expect(screen.queryByText(told), `${name}, answer ${asked}`).not.toBeNull();
      }
      fetched.mockImplementationOnce(good);
      await timer.ask();
      expect(screen.queryByText(HELP), name).not.toBeNull();
      fetched.mockImplementationOnce(refused);
      await timer.ask();
      expect(screen.queryByText(told), name).not.toBeNull();

      expect(timer.waits, name).toEqual([2000, 2000, 4000, 8000, 15000, 15000, 2000, 2000]);
      expect(reload, name).not.toHaveBeenCalled();
      Object.defineProperty(globalThis, "location", realLocation);
      vi.restoreAllMocks();
    }
  }),
);

test(
  "the questions end with their page: the page that replaces it asks for no state of the update",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1676", async () => {
    const timer = polls();
    const fetched = vi.spyOn(globalThis, "fetch").mockImplementation(good);
    const page = await openStaging();
    await timer.ask();
    expect(fetched).toHaveBeenCalledTimes(1);
    const signal = fetched.mock.calls[0]![1]!.signal!;
    const sessions = await sample("sessions");
    page.answer(() => ({ page: sessions }));

    await act(async () => router.visit("/sessions"));
    await screen.findByRole("heading", { level: 1, name: "Admin sessions" });

    expect(signal.aborted).toBe(true);
    await timer.ask();
    expect(timer.waits).toHaveLength(2);
  }),
);

test(
  "while the update is started the dialog cannot be left and it opens again for another try after the request failed",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1322", async () => {
    const data = await sample("updates");
    const update = data.props.update as Record<string, unknown>;
    const page = await openPage(data, {
      props: { update: { ...update, availability: "UPDATE_AVAILABLE", latestVersion: "18.9.0", canApply: true } },
    });
    let fail: (reason: Error) => void = () => {};
    page.answer(() => new Promise((_, reject) => (fail = reject)));
    const quiet = router.on("networkError", () => false);
    try {
      await page.user.click(screen.getByRole("button", { name: "Update now" }));
      const open = await dialog("Confirm server update");
      await page.user.click(screen.getByRole("button", { name: "Verify & update" }));

      expect(screen.getByRole<HTMLButtonElement>("button", { name: "Starting update…" }).disabled).toBe(true);
      expect(screen.getByRole<HTMLButtonElement>("button", { name: "Cancel" }).disabled).toBe(true);
      expect(screen.getByText("Starting release download and signature verification…")).toBeDefined();
      await page.user.keyboard("{Escape}");
      await page.user.click(screen.getByRole("button", { name: "Close" }));
      expect(screen.getByRole("dialog", { name: "Confirm server update" })).toBe(open);

      await act(async () => fail(new TypeError("offline")));

      expect((await screen.findByRole<HTMLButtonElement>("button", { name: "Verify & update" })).disabled).toBe(false);
      expect(screen.getByRole<HTMLButtonElement>("button", { name: "Cancel" }).disabled).toBe(false);
      // the person is told that the result is not known
      expect((await screen.findByRole("alert")).textContent).toContain("could not be confirmed");
      await page.user.keyboard("{Escape}");
      await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    } finally {
      quiet();
    }
  }),
);

test(
  "an answer about the update that comes after its page was left loads nothing anew",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1734", async () => {
    const timer = polls();
    let answer!: (response: Response) => void;
    vi.spyOn(globalThis, "fetch").mockImplementation(() => new Promise((resolve) => (answer = resolve)));
    const page = await openStaging();
    const asked = timer.run();
    const sessions = await sample("sessions");
    page.answer(() => ({ page: sessions }));
    await act(async () => router.visit("/sessions"));
    await screen.findByRole("heading", { level: 1, name: "Admin sessions" });
    const reload = watchReload();

  await act(async () => {
    answer(new Response(JSON.stringify({ state: "PENDING", currentVersion: "15.0.2" }), { status: 200 }));
    await asked;
  });

  expect(reload).not.toHaveBeenCalled();
}));
