// SPDX-License-Identifier: AGPL-3.0-or-later
// The forms that edit settings: what they show, what they keep and what they send.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { label } from "@/lib/labels";
import { t } from "@/lib/i18n";
import { dialog, type Opened, openPage, type PageData, sample } from "./page";

veridgerKind("CLI");

type Reply = Awaited<ReturnType<Parameters<Opened["answer"]>[0]>>;

function held() {
  let release!: (reply: Reply) => void;
  const reply = new Promise<Reply>((resolve) => (release = resolve));
  return { reply, release };
}

const withProps = (page: PageData, props: Record<string, unknown>): PageData => ({ ...page, props: { ...page.props, ...props } });

/** Opens the menu of the row that holds `text` and takes one of its actions. */
async function rowAction(user: Opened["user"], text: string, action: string) {
  const row = screen.getAllByRole("row").find((one) => within(one).queryByText(text, { exact: true }));
  if (!row) throw new Error(`there is no row with ${text}`);
  await user.click(within(row).getByRole("button", { name: t("ui.more") }));
  await user.click(await screen.findByRole("menuitem", { name: action }));
}

test(
  "project attributes whose stored value cannot be read keep the project from being saved and are not replaced by defaults",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1532", async () => {
    const page = await sample("projects");
    const stored = page.props.projectAttrJson as Record<string, string>;
    const { user, sent } = await openPage(withProps(page, { projectAttrJson: { ...stored, STUDIO: "{broken" } }));

    await rowAction(user, "STUDIO", t("projects.action.edit"));
    const broken = await dialog(t("projects.edit"));
    expect(within(broken).getByRole("alert").textContent).toContain(t("form.storedUnreadable"));
    expect(within(broken).getByRole("button", { name: t("common.save") })).toHaveProperty("disabled", true);
    expect(within(broken).queryByRole("group", { name: t("projects.quick.workRules") })).toBeNull();
    expect(sent).toHaveLength(0);
    await user.click(within(broken).getByRole("button", { name: t("common.close") }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    await rowAction(user, "HANDBOOK", t("projects.action.edit"));
    const readable = await dialog(t("projects.edit"));
    expect(within(readable).queryByRole("alert")).toBeNull();
    expect(within(readable).getByRole("button", { name: t("common.save") })).toHaveProperty("disabled", false);
    expect(within(readable).getByRole("group", { name: t("projects.quick.workRules") })).toBeTruthy();
  }),
);

test(
  "switching the project of a new test case keeps what was typed and chosen, and does not send a choice the new project lacks",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1534", async () => {
    const page = await sample("test-new");
    const tags = page.props.tagChoices as { code: string }[];
    const milestones = page.props.activeMilestones as { id: string; name: string }[];
    const choice = page.props.choice as Record<string, unknown>;
    const { user, sent, answer } = await openPage(page);
    const title = () => screen.getByRole<HTMLInputElement>("textbox", { name: t("col.title") });
    const kind = () => screen.getByRole<HTMLSelectElement>("combobox", { name: t("tests.cases.kind") });
    const tag = (code: string) => screen.queryByRole<HTMLInputElement>("checkbox", { name: new RegExp(`\\b${code}\\b`) });

    await user.type(title(), "Keeps the typed title");
    await user.type(screen.getByRole("textbox", { name: t("tests.cases.purpose") }), "Keeps the typed purpose");
    await user.selectOptions(kind(), "INT");
    await user.click(tag("EXPORT")!);
    await user.click(tag("IME")!);
    await user.click(screen.getByRole("checkbox", { name: milestones[0]!.name }));
    await user.selectOptions(screen.getByRole("combobox", { name: t("common.project") }), "PAYMENTS");
    expect(screen.getByRole("button", { name: t("tests.cases.addSubmit") })).toHaveProperty("disabled", true);

    answer(() => ({
      page: {
        ...withProps(page, {
          choice: { ...choice, selected: "PAYMENTS" },
          tagChoices: tags.filter((one) => one.code !== "IME"),
          activeMilestones: [{ id: "payments-ms-1", name: "Payments 1.0" }],
        }),
        url: "/tests/new?project=PAYMENTS",
      },
    }));
    await user.click(screen.getByRole("button", { name: t("tests.cases.switchProject") }));
    await screen.findByRole("checkbox", { name: "Payments 1.0" });

    expect(title().value).toBe("Keeps the typed title");
    expect(kind().value).toBe("INT");
    expect(tag("EXPORT")!.checked).toBe(true);
    expect(tag("IME")).toBeNull();
    await user.click(screen.getByRole("button", { name: t("tests.cases.addSubmit") }));
    await waitFor(() => expect(sent.at(-1)!.method).toBe("POST"));
    expect(sent.at(-1)!.form).toMatchObject({ project: "PAYMENTS", title: "Keeps the typed title", kind: "INT", tags: "EXPORT" });
    expect(sent.at(-1)!.form).not.toHaveProperty("milestoneIds");
  }),
);

test(
  "the locked format and code group of a system attribute cannot be changed and are still sent once with their values",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1551", async () => {
    const { user, sent } = await openPage("project-attributes");

    await rowAction(user, "kind", t("attrs.edit"));
    const editor = await dialog(t("attrs.modal.editTitle"));
    expect(within(editor).getByRole("textbox", { name: t("attrs.name") })).toHaveProperty("readOnly", true);
    expect(within(editor).getByRole("combobox", { name: t("attrs.type") })).toHaveProperty("disabled", true);
    expect(within(editor).getByRole("combobox", { name: t("attrs.codeGroup") })).toHaveProperty("disabled", true);
    await user.click(within(editor).getByRole("button", { name: t("attrs.submit") }));

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.form).toMatchObject({ name: "kind", type: "CODE", codeGroup: "PROJECT_KIND" });
  }),
);

test(
  "a refused edit of a system attribute stays locked and sends the locked values again, and a refused new attribute stays free",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1555", async () => {
    const page = await sample("project-attributes");
    const { user, sent, answer } = await openPage(page);
    answer(() => ({ status: 400, page: withProps(page, { formErrorDetail: "The name is refused.", fieldErrors: { nameKo: "Refused." } }) }));

    await rowAction(user, "kind", t("attrs.edit"));
    const editor = await dialog(t("attrs.modal.editTitle"));
    await user.click(within(editor).getByRole("button", { name: t("attrs.submit") }));
    await within(editor).findByText("The name is refused.");
    expect(within(editor).getByRole("textbox", { name: t("attrs.name") })).toHaveProperty("readOnly", true);
    expect(within(editor).getByRole("combobox", { name: t("attrs.type") })).toHaveProperty("disabled", true);
    expect(within(editor).getByRole("combobox", { name: t("attrs.codeGroup") })).toHaveProperty("disabled", true);
    await user.click(within(editor).getByRole("button", { name: t("attrs.submit") }));
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1]!.form).toMatchObject({ name: "kind", type: "CODE", codeGroup: "PROJECT_KIND" });
    await user.click(within(editor).getByRole("button", { name: t("common.close") }));
    await user.click(await screen.findByRole("button", { name: t("modal.dirtyDiscard") }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    await user.click(screen.getByRole("button", { name: t("attrs.modal.addTitle") }));
    const added = await dialog(t("attrs.modal.addTitle"));
    await user.click(within(added).getByRole("button", { name: t("attrs.submit") }));
    await within(added).findByText("The name is refused.");
    expect(within(added).getByRole("textbox", { name: t("attrs.name") })).toHaveProperty("readOnly", false);
    expect(within(added).getByRole("combobox", { name: t("attrs.type") })).toHaveProperty("disabled", false);
  }),
);

test(
  "the note of rule enforcement names the hook version and the waiting authors, follows the choice, and hides the check without verification",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1527", async () => {
    const page = await sample("projects");
    const fields = page.props.attributeFields as { name: string; def: { nameEn: string } }[];
    const enforce = fields.find((field) => field.name === "rules_enforce")!.def.nameEn;
    const { user } = await openPage(withProps(page, { verificationOff: ["HANDBOOK"] }));
    const select = (form: HTMLElement) => within(form).getByRole<HTMLSelectElement>("combobox", { name: enforce });
    const options = (form: HTMLElement) => [...select(form).options].map((option) => option.value);

    await rowAction(user, "STUDIO", t("projects.action.edit"));
    const studio = await dialog(t("projects.edit"));
    expect(studio.textContent).not.toContain(t("projects.rulesEnforce.info", "18.0.0", "16"));
    await user.selectOptions(select(studio), "ACK");
    expect(studio.textContent).toContain(t("projects.rulesEnforce.info", "18.0.0", "16"));
    expect(options(studio)).toContain("CHECK");
    await user.selectOptions(select(studio), "NONE");
    expect(studio.textContent).not.toContain(t("projects.rulesEnforce.info", "18.0.0", "16"));
    await user.click(within(studio).getByRole("button", { name: t("common.close") }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    await rowAction(user, "HANDBOOK", t("projects.action.edit"));
    const handbook = await dialog(t("projects.edit"));
    expect(options(handbook)).not.toContain("CHECK");
    expect(handbook.textContent).toContain(t("projects.rulesEnforce.checkRequiresVerify"));
  }),
);

test(
  "the whole chosen storage directory is written under its list, also after another choice",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1655", async () => {
    const first = "/var/lib/veridger/attachments";
    const second = "/var/lib/veridger/attachments/locations/a-very-long-directory-name-that-a-closed-list-cuts-off";
    const page = await sample("attachments");
    const { user } = await openPage(withProps(page, { storagePaths: [first, second] }));
    const list = screen.getByRole("combobox", { name: t("attachments.storage.path") });

    expect(screen.getByText(first, { selector: "form code" })).toBeTruthy();
    await user.selectOptions(list, second);
    expect(screen.getByText(second, { selector: "form code" })).toBeTruthy();
    expect(screen.queryByText(first, { selector: "form code" })).toBeNull();
  }),
);

test(
  "while a dialog form is sent all of its send buttons are disabled, and each works again when the write is refused",
  veridgerCase("PG_LEDGER_MCP-TC-CLI-1669", async () => {
    const page = await sample("rule-set");
    const { user, sent, answer } = await openPage(page);
    await user.click(screen.getByRole("button", { name: t("rules.draft.addTitle") }));
    const editor = await dialog(t("rules.draft.addTitle"));
    const apply = () => within(editor).getByRole<HTMLButtonElement>("button", { name: t("rules.draft.apply") });
    const gather = () => within(editor).getByRole<HTMLButtonElement>("button", { name: t("rules.draft.save") });
    const write = held();
    answer(() => write.reply);

    await user.click(apply());
    await waitFor(() => expect(apply().disabled).toBe(true));
    expect(gather().disabled).toBe(true);
    await user.click(apply());
    await user.click(gather());
    expect(sent).toHaveLength(1);

    write.release({ status: 400, page: withProps(page, { formErrorDetail: "The rule is refused." }) });
    await waitFor(() => expect(apply().disabled).toBe(false));
    expect(gather().disabled).toBe(false);
  }),
);

test("an empty list of projects offers to add the first one", veridgerCase("PG_LEDGER_MCP-TC-CLI-1726", async () => {
  const page = await sample("projects");
  const { user } = await openPage(withProps(page, { projects: [] }));

  expect(screen.getByText(t("projects.none"))).toBeTruthy();
  await user.click(screen.getAllByRole("button", { name: t("projects.add") }).at(-1)!);
  expect(await dialog(t("projects.add"))).toBeTruthy();
}));

test("the codes of a group are searched in the browser and the search can be reset", veridgerCase("PG_LEDGER_MCP-TC-CLI-1727", async () => {
  const { user, sent } = await openPage("codes");
  const search = screen.getByRole("textbox", { name: t("codes.search.label") });

  await user.type(search, "no such code");
  expect(screen.getByText(t("common.noMatch"))).toBeTruthy();
  await user.click(screen.getByRole("button", { name: t("common.resetFilters") }));
  expect(screen.queryByText(t("common.noMatch"))).toBeNull();
  expect(screen.getByRole("table").textContent).toContain(label("codeState", "ACTIVE"));
  expect(sent).toHaveLength(0);
}));
