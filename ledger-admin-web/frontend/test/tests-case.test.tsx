// SPDX-License-Identifier: AGPL-3.0-or-later
// The pages of the test cases: their list, one case with its links, and the form of a new one.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { label } from "@/lib/labels";
import { choose, closeDialog, dialog, headAction, openPage, openPanel, openPart, openText, sample, severalFilter, takeAction, withProps } from "./page";

veridgerKind("INT");

const region = (name: string) => screen.getByRole("region", { name });
/** Opens one of the tabs inside the linked records: the milestones, the specifications or the records. */
const linked = async (user: Awaited<ReturnType<typeof openPage>>["user"], tab: "Milestones" | "Specs" | "Records") => user.click(screen.getByRole("tab", { name: new RegExp(`^${tab}`) }));
const asked = (url: string) => new URL(url, "http://console.test");

test(
  "the page of a test case shows every part of the case and its details and milestones, and the next results keep the reader on the page of the case",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10397", async () => {
    const page = await sample("test-case");
    const paging = { ...(page.props.paging as object), hasNext: true, nextHref: "/tests/STUDIO-TC-UNIT-0004?limit=1&cursor=next" };
    for (const device of ["desktop", "tablet", "phone"] as const) {
      const { user, sent, answer } = await openPage(withProps(page, { paging }), { device });
      answer((request) => ({ page: { ...withProps(page, { paging }), url: request.url } }));

      expect(screen.getByRole("heading", { level: 1 }).textContent).toBe("레이어 200개를 2초 안에 그린다");
      for (const name of ["Purpose", "Preconditions", "Inputs", "Steps", "Expected result", "Postconditions", "Environment"]) {
        expect(await openText(user, name), name).toBeDefined();
      }
      await openPart(user, "Linked records");
      expect(within(region("Linked milestones")).getByRole("link", { name: "2.0.0" }).getAttribute("href")).toContain("milestoneId=studio-ms-3");
      await linked(user, "Specs");
      expect(region("Specifications it checks")).toBeDefined();
      expect((await openPanel(user, "Details")).textContent).toContain("스튜디오 편집기");
      await closeDialog(user);
      expect(screen.getByText("Last result")).toBeDefined();

      await openPart(user, "Results");
      await user.click(screen.getByRole("link", { name: /next/i }));
      await waitFor(() => expect(sent).toHaveLength(1));
      expect(asked(sent[0]!.url).searchParams.get("cursor")).toBe("next");
      expect(screen.getByRole("heading", { level: 1 }).textContent).toBe("레이어 200개를 2초 안에 그린다");
      expect(within(screen.getByRole("tabpanel", { name: /^Results/ })).getByRole("region", { name: /results/i })).toBeDefined();
    }
  }),
);

test(
  "a refused specification link of a test case is shown with the specifications with what was typed, and a refused milestone link is shown once, with the milestones",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10398", async () => {
    const page = await sample("test-case");
    const { user, sent, answer } = await openPage(page);
    await openPart(user, "Linked records");
    await linked(user, "Specs");

    answer(() => ({ status: 400, page: withProps(page, { formErrorDetail: "There is no such specification.", typedSpecId: "NO-SUCH-SPEC" }) }));
    const specs = () => region("Specifications it checks");
    await user.type(within(specs()).getByRole("textbox", { name: "Specification ID" }), "NO-SUCH-SPEC");
    await user.click(within(specs()).getByRole("button", { name: "Link specification" }));
    await waitFor(() => expect(within(specs()).getByRole("alert").textContent).toContain("There is no such specification."));
    expect((within(specs()).getByRole("textbox", { name: "Specification ID" }) as HTMLInputElement).value).toBe("NO-SUCH-SPEC");
    expect(screen.getAllByRole("alert")).toHaveLength(1);
    expect(sent[0]).toMatchObject({ method: "POST", url: "/tests/STUDIO-TC-UNIT-0004/specs", form: { specId: "NO-SUCH-SPEC" } });

    answer(() => ({ status: 400, page: withProps(page, { formErrorDetail: "The operation key is missing.", milestoneFormFailed: true }) }));
    const milestones = () => region("Linked milestones");
    await linked(user, "Milestones");
    // no milestone is chosen beforehand, so the button waits for a choice
    expect(within(milestones()).getByRole("button", { name: "Link milestone" })).toHaveProperty("disabled", true);
    await user.selectOptions(within(milestones()).getByRole("combobox"), "studio-ms-5");
    await user.click(within(milestones()).getByRole("button", { name: "Link milestone" }));
    await waitFor(() => expect(within(milestones()).getByRole("alert").textContent).toContain("The operation key is missing."));
    expect(screen.getAllByRole("alert")).toHaveLength(1);
    expect(sent[1]).toMatchObject({ method: "POST", url: "/tests/STUDIO-TC-UNIT-0004/milestones", form: { milestoneId: "studio-ms-5" } });
  }),
);

test(
  "the link of the list to the other milestones of a test case leads to the milestones on its page",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10399", async () => {
    await openPage("tests");
    const others = screen.getAllByRole("link").find((one) => /^\+1 more\s+Linked milestones$/.test(one.textContent!))!;
    const address = new URL(others.getAttribute("href")!, "http://console.test");
    expect(address.pathname).toBe("/tests/STUDIO-TC-CLI-0001");
    expect(address.hash).toBe("#links");

    await openPage({ ...(await sample("test-case")), url: "/tests/STUDIO-TC-UNIT-0004#links" });
    expect(region("Linked milestones")).toBeDefined();
  }),
);

test("a link of a milestone or a specification is removed by the button that names it", veridgerCase("PG_LEDGER_MCP-TC-INT-10630", async () => {
  const { user, sent } = await openPage("test-case");
  await openPart(user, "Linked records");
  const unlink = async (name: string) => {
    await takeAction(user, screen.getAllByRole("row", { name: new RegExp(name) })[0]!, `Unlink ${name}`);
  };

  // a milestone is asked first: linked again, the results from before are no longer counted
  await unlink("2.0.0");
  const asked = await screen.findByRole("alertdialog");
  expect(sent).toHaveLength(0);
  await user.click(within(asked).getByRole("button", { name: "Unlink" }));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]).toMatchObject({ url: "/tests/STUDIO-TC-UNIT-0004/milestones", form: { milestoneId: "studio-ms-3", remove: "true", operationKey: "6aab466c-4f66-4228-baf6-05ff01225dd2" } });

  await linked(user, "Specs");
  await unlink("STUDIO-S-0006");
  await waitFor(() => expect(sent).toHaveLength(2));
  expect(sent[1]).toMatchObject({ url: "/tests/STUDIO-TC-UNIT-0004/specs", form: { specId: "STUDIO-S-0006", linkNo: "2", remove: "true" } });
}));

test("a test case is edited in a dialog, and a refused edit keeps what was typed beside the reason", veridgerCase("PG_LEDGER_MCP-TC-INT-10631", async () => {
  const page = await sample("test-case");
  const { user, sent, answer } = await openPage(page);

  await headAction(user, "Edit test case");
  const box = await dialog("Edit test case");
  const title = () => within(box).getByRole("textbox", { name: "Title" }) as HTMLInputElement;
  await user.clear(title());
  await user.type(title(), "A new title");
  answer(() => ({ status: 409, page: withProps(page, { formErrorDetail: "Changed meanwhile.", formOutdated: true, editFormFailed: true, fieldErrors: { title: "Choose another title." } }) }));
  await user.click(within(box).getByRole("button", { name: "Save" }));

  await waitFor(() => expect(within(box).getByRole("alert").textContent).toContain("Changed meanwhile."));
  expect(within(box).getByRole("button", { name: "Load the present content" })).toBeDefined();
  expect(title().value).toBe("A new title");
  expect(title().getAttribute("aria-invalid")).toBe("true");
  expect(sent[0]).toMatchObject({ url: "/tests/STUDIO-TC-UNIT-0004/edit", form: { title: "A new title", expectedVersion: "2", state: "ACTIVE" } });
}));

test("retiring a test case asks first and sends every text of the case with it", veridgerCase("PG_LEDGER_MCP-TC-INT-10632", async () => {
  const { user, sent } = await openPage("test-case");

  await headAction(user, "Retire");
  const box = await dialog("Retire STUDIO-TC-UNIT-0004?");
  expect(box.textContent).toContain("The case stays with its old results, but it no longer counts.");
  await user.type(within(box).getByRole("textbox", { name: "Reason" }), "Checked elsewhere");
  await user.click(within(box).getByRole("button", { name: "Retire" }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toMatchObject({ state: "RETIRED", title: "레이어 200개를 2초 안에 그린다", steps: "1. 새 문서를 만든다.\n2. 이름을 넣고 저장한다.\n3. 앱을 다시 시작해 연다.", reason: "Checked elsewhere" });
}));

test("the list of the test cases is narrowed by its filters, and an empty narrowed list offers to reset them", veridgerCase("PG_LEDGER_MCP-TC-INT-10633", async () => {
  const page = await sample("tests");
  const { user, sent } = await openPage(page);

  await choose(user, severalFilter("State"), label("testCaseState", "RETIRED"));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(asked(sent[0]!.url).searchParams.get("state")).toBe("RETIRED");

  await openPage(withProps(page, { page: { ...(page.props.page as object), items: [] }, hasFilters: true, resetHref: "/tests?project=STUDIO" }));
  expect(screen.getByText("No items match the current filters.")).toBeDefined();
  expect(screen.getByRole("link", { name: "Reset filters" }).getAttribute("href")).toBe("/tests?project=STUDIO");
}));

test("a project without test cases is told so on the list and on the form of a new case, on every device", veridgerCase("PG_LEDGER_MCP-TC-INT-10634", async () => {
  for (const device of ["desktop", "tablet", "phone"] as const) {
    for (const name of ["tests", "test-new"]) {
      await openPage(name, { device, props: { testsEnabled: false } });
      expect(screen.getByText("Test cases are turned off for this project")).toBeDefined();
      expect(screen.getByRole("link", { name: "Enable test cases in Projects" }).getAttribute("href")).toBe("/projects");
    }
  }
}));

test("a new test case is registered with its texts, tags and milestones, and a refusal marks the field", veridgerCase("PG_LEDGER_MCP-TC-INT-10635", async () => {
  const page = await sample("test-new");
  const { user, sent, answer } = await openPage(page);

  await user.type(screen.getByRole("textbox", { name: "Title" }), "Saves a long name");
  await user.type(screen.getByRole("textbox", { name: "Purpose" }), "The file opens again.");
  await user.click(screen.getByRole("checkbox", { name: "2.1.0" }));
  await user.click(screen.getByRole("checkbox", { name: /EXPORT/ }));
  answer(() => ({ status: 400, page: withProps(page, { formErrorDetail: "Refused.", fieldErrors: { title: "Taken." } }) }));
  await user.click(screen.getByRole("button", { name: "Register case" }));

  await waitFor(() => expect(screen.getByRole("alert").textContent).toContain("Refused."));
  const title = screen.getByRole("textbox", { name: "Title" }) as HTMLInputElement;
  expect(title.getAttribute("aria-invalid")).toBe("true");
  expect(title.value).toBe("Saves a long name");
  expect(document.activeElement).toBe(title);
  expect(sent[0]).toMatchObject({ url: "/tests", form: { project: "STUDIO", kind: "MANUAL", title: "Saves a long name", milestoneIds: "studio-ms-5", tags: "EXPORT" } });
}));

test("choosing another project for a new case asks to switch before it can be registered", veridgerCase("PG_LEDGER_MCP-TC-INT-10636", async () => {
  const { user, sent } = await openPage("test-new");

  await user.selectOptions(screen.getByRole("combobox", { name: "Project" }), "PAYMENTS");
  expect((screen.getByRole("button", { name: "Register case" }) as HTMLButtonElement).disabled).toBe(true);
  await user.click(screen.getByRole("button", { name: "Switch project" }));

  await waitFor(() => expect(sent).toHaveLength(1));
  expect(asked(sent[0]!.url).searchParams.get("project")).toBe("PAYMENTS");
}));

test("the list shows the summary of a test case, the start of a long title without one, and the newest milestone", veridgerCase("PG_LEDGER_MCP-TC-INT-10637", async () => {
  const page = await sample("tests");
  const [first] = (page.props.page as { items: Record<string, unknown>[] }).items;
  const long = "a".repeat(100);
  const items = [{ ...first, id: "CASE-SUM", summary: "Columns of the export", title: long }, { ...first, id: "CASE-LONG", summary: null, title: long }];
  await openPage(withProps(page, { page: { ...(page.props.page as object), items } }));

  expect(screen.getByRole("link", { name: "Columns of the export" })).toBeDefined();
  expect(screen.getByRole("link", { name: `${"a".repeat(80)}…` })).toBeDefined();
  expect(screen.getAllByRole("link", { name: "2.0.1" })).toHaveLength(2);
}));

test("the list cuts a title after eighty characters, a character of two units counting as one", veridgerCase("PG_LEDGER_MCP-TC-INT-10638", async () => {
  const data = await sample("tests");
  const page = data.props.page as { items: { title: string; summary: string | null }[] };
  const [first, second] = page.items;
  first!.summary = second!.summary = null;
  first!.title = "😀".repeat(60);
  second!.title = "가".repeat(81);
  await openPage(data);
  expect(screen.getByText(first!.title)).toBeTruthy();
  expect(screen.getByText(`${"가".repeat(80)}…`)).toBeTruthy();
}));
