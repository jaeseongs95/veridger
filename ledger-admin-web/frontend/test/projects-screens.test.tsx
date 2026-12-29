// SPDX-License-Identifier: AGPL-3.0-or-later
// The projects and their attributes: the forms, the list and what a row offers.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { dialog, type Opened, openPage, type PageData, sample } from "./page";

veridgerKind("INT");

type Project = { id: string; code: string; displayName: string; active: boolean; version: number };
type Field = { name: string; def: Record<string, unknown>; control: string; codes: Record<string, unknown>[]; suggestTests: string[] };

const projectsOf = (page: PageData) => page.props.projects as Project[];
const withProps = (page: PageData, props: Record<string, unknown>): PageData => ({ ...page, props: { ...page.props, ...props } });
const refused = (page: PageData, props: Record<string, unknown>, status = 400) => () => ({ status, page: withProps(page, props) });

async function headAction(user: Opened["user"], name: string) {
  const button = screen.queryByRole("button", { name });
  if (button) return user.click(button);
  await user.click(screen.getAllByRole("button", { name: t("ui.more") })[0]!);
  await user.click(await screen.findByRole("menuitem", { name }));
}

async function rowMenu(user: Opened["user"], text: string) {
  const row = screen.getAllByRole("row").find((one) => within(one).queryByText(text, { exact: true }));
  if (!row) throw new Error(`there is no row with ${text}`);
  await user.click(within(row).getByRole("button", { name: t("ui.more") }));
}

async function rowAction(user: Opened["user"], text: string, action: string) {
  await rowMenu(user, text);
  await user.click(await screen.findByRole("menuitem", { name: action }));
}

const describedBy = (input: HTMLElement) =>
  (input.getAttribute("aria-describedby") ?? "")
    .split(" ")
    .map((id) => document.getElementById(id)?.textContent ?? "")
    .join(" ");

/** The attributes of the sample with one more kind and the enforcement of rules. */
function attributeFields(page: PageData): Field[] {
  const fields = page.props.attributeFields as Field[];
  const kind = fields.find((field) => field.name === "kind")!;
  const flag = fields.find((field) => field.name === "test_cases")!;
  const code = (value: string, nameKo: string, nameEn: string) => ({ ...kind.codes[0], code: { value }, nameKo, nameEn });
  return [
    ...fields.filter((field) => field.name !== "rules_enforce").map((field) => (field.name === "kind" ? { ...field, codes: [...field.codes, code("research", "연구", "Research")] } : field)),
    {
      ...flag,
      name: "rules_enforce",
      control: "select",
      def: { ...flag.def, name: "rules_enforce", nameKo: "규칙 집행", nameEn: "Rules enforcement", type: "CODE", showWhen: null, defaultValue: "NONE" },
      codes: [code("NONE", "없음", "Off"), code("CHECK", "검사", "Check")],
    },
  ];
}

test(
  "the form that adds a project shows the rule of the id and the code before anything is typed, with the length of the domain rule, and marks no input",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7844", async () => {
    for (const locale of ["en", "ko"]) {
      const { user } = await openPage("projects", { app: { locale } });
      await headAction(user, t("projects.add"));
      const form = await dialog(t("projects.add"));
      const id = within(form).getByRole("textbox", { name: t("projects.id.label") });
      const code = within(form).getByRole("textbox", { name: t("projects.code.label") });

      expect(describedBy(id)).toBe(t("projects.id.hint"));
      expect(describedBy(code)).toBe(t("projects.code.hint"));
      if (locale === "ko") expect(describedBy(code)).toContain("영문 대문자로 시작하고, 이어서 영문 대문자, 숫자, 밑줄만 쓸 수 있으며");
      else expect(describedBy(code)).toContain("Start with an uppercase letter, then use uppercase letters, digits or underscores, up to 32 characters in all.");
      expect(id.getAttribute("maxlength")).toBe("64");
      expect(code.getAttribute("maxlength")).toBe("32");
      expect(within(form).queryAllByRole("textbox").filter((one) => one.hasAttribute("aria-invalid"))).toEqual([]);
    }
  }),
);

test(
  "the dialogs that add and change a project name the attributes and their codes in the language of the page",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7837", async () => {
    const page = await sample("projects");
    const project = projectsOf(page).find((one) => one.id === "STUDIO")!;
    for (const [locale, names, kinds] of [
      ["en", ["Kind", "Test cases", "Test gate", "Rules enforcement"], ["Software", "Data", "Research"]],
      ["ko", ["구분", "테스트 케이스 사용", "테스트 완료 차단", "규칙 집행"], ["소프트웨어", "연구"]],
    ] as const) {
      const { user } = await openPage(withProps(page, { attributeFields: attributeFields(page) }), { app: { locale } });
      for (const edit of [false, true]) {
        if (edit) await rowAction(user, project.id, t("projects.action.edit"));
        else await headAction(user, t("projects.add"));
        const form = await dialog(t(edit ? "projects.edit" : "projects.add"));
        const select = (name: string) => within(form).getByRole("combobox", { name });
        await user.selectOptions(select(names[1]), "Y");
        expect(within(form).getByRole("group", { name: names[0] })).toBeTruthy();
        for (const kind of kinds) expect(within(form).getAllByRole("checkbox", { name: kind }).length).toBeGreaterThan(0);
        for (const name of names.slice(1)) expect(select(name)).toBeTruthy();
        if (locale === "en") for (const korean of ["구분", "소프트웨어", "테스트 케이스", "테스트 게이트", "규칙 집행"]) expect(form.textContent).not.toContain(korean);
        await user.keyboard("{Escape}");
        await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
      }
    }
  }),
);

test("a project is added with what was typed, and a refused one stays open with the wrong input marked and described", veridgerCase("PG_LEDGER_MCP-TC-INT-10599", async () => {
  const page = await sample("projects");
  const { user, sent, answer } = await openPage(page);
  answer(refused(page, { formErrorDetail: "Check the marked fields below.", fieldErrors: { id: "The ID is taken." } }, 409));

  await headAction(user, t("projects.add"));
  const form = await dialog(t("projects.add"));
  const id = within(form).getByRole("textbox", { name: t("projects.id.label") });
  await user.type(id, "STUDIO");
  await user.click(within(form).getByRole("button", { name: t("projects.submit") }));

  await waitFor(() => expect(id.getAttribute("aria-invalid")).toBe("true"));
  expect(describedBy(id)).toContain("The ID is taken.");
  expect(document.activeElement).toBe(id);
  expect(sent[0]!.form).toMatchObject({ id: "STUDIO" });
}));

test("a refused change of a project marks its description once and tells of the refusal once", veridgerCase("PG_LEDGER_MCP-TC-INT-10600", async () => {
  const page = await sample("projects");
  const { user, answer } = await openPage(page);
  answer(refused(page, { formErrorDetail: "Check the marked fields below.", fieldErrors: { title: "Too long." } }));

  await rowAction(user, "STUDIO", t("projects.action.edit"));
  const form = await dialog(t("projects.edit"));
  await user.click(within(form).getByRole("button", { name: t("common.save") }));

  await waitFor(() => expect(within(form).getByRole("textbox", { name: t("projects.description") }).getAttribute("aria-invalid")).toBe("true"));
  expect(within(form).getAllByText("Too long.")).toHaveLength(1);
  expect(screen.getAllByRole("alert", { hidden: true })).toHaveLength(1);
}));

test("a project without the verification rule is told that checking the work rules needs it", veridgerCase("PG_LEDGER_MCP-TC-INT-10601", async () => {
  const page = await sample("projects");
  const { user } = await openPage(withProps(page, { attributeFields: attributeFields(page), verificationOff: ["STUDIO"] }));

  await rowAction(user, "STUDIO", t("projects.action.edit"));
  const form = await dialog(t("projects.edit"));
  expect(within(form).getAllByText(t("projects.rulesEnforce.checkRequiresVerify"))[0]).toBeTruthy();
  const enforce = within(form).getByRole("combobox", { name: "Rules enforcement" });
  expect(within(enforce).queryByRole("option", { name: "Check" })).toBeNull();
}));

test("the list shows the active projects until another state is chosen, and tells the state of each as text", veridgerCase("PG_LEDGER_MCP-TC-INT-10602", async () => {
  const page = await sample("projects");
  const [first, ...rest] = projectsOf(page);
  const { user } = await openPage(withProps(page, { projects: [{ ...first!, active: false }, ...rest] }));
  const rowOf = (id: string) => screen.queryAllByRole("row").find((row) => within(row).queryByText(id, { exact: true }));

  expect(rowOf(first!.id)).toBeUndefined();
  expect(within(rowOf(rest[0]!.id)!).getByText(t("projects.active"))).toBeTruthy();
  await user.selectOptions(screen.getByRole("combobox", { name: t("common.state") }), "");
  await waitFor(() => expect(within(rowOf(first!.id)!).getByText(t("projects.inactive"))).toBeTruthy());
}));

test("the actions of a row send the version of the row, and stopping or deactivating is confirmed first", veridgerCase("PG_LEDGER_MCP-TC-INT-10603", async () => {
  const page = await sample("projects");
  const other = projectsOf(page).find((one) => one.id === "HANDBOOK")!;
  const { user, sent } = await openPage(page);
  const confirm = async (name: string) => user.click(within(await screen.findByRole("alertdialog")).getByRole("button", { name }));

  await rowAction(user, other.id, t("projects.default.set"));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toEqual({ id: other.id, version: String(other.version), primary: "true", shown: page.props.defaultShown });
  await rowAction(user, other.id, t("projects.verify.stop"));
  expect(sent).toHaveLength(1);
  await confirm(t("projects.verify.stop"));
  await waitFor(() => expect(sent).toHaveLength(2));
  expect(sent[1]!.form).toEqual({ id: other.id, version: String(other.version), required: "false" });
  await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
  await rowAction(user, other.id, t("projects.action.deactivate"));
  await confirm(t("projects.action.deactivate"));
  await waitFor(() => expect(sent).toHaveLength(3));
  expect(sent[2]!.form).toEqual({ id: other.id, version: String(other.version), active: "false" });
}));

test("a refused row sends again the version that it showed, until the page is loaded anew", veridgerCase("PG_LEDGER_MCP-TC-INT-10604", async () => {
  const page = await sample("projects");
  const other = projectsOf(page).find((one) => one.id === "HANDBOOK")!;
  const { user, sent } = await openPage(withProps(page, { refusedRow: { id: other.id, version: other.version - 1 } }));

  await rowAction(user, other.id, t("projects.default.set"));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form.version).toBe(String(other.version - 1));
}));

test("the menu of a row opens the pages of the project", veridgerCase("PG_LEDGER_MCP-TC-INT-10605", async () => {
  const { user } = await openPage("projects");

  await rowAction(user, "STUDIO", t("projects.open"));
  const links = await dialog(t("projects.open"));
  expect(within(links).getByRole("link", { name: t("nav.issues") }).getAttribute("href")).toContain("/issues?project=STUDIO");
}));

test("a console without projects offers to add one", veridgerCase("PG_LEDGER_MCP-TC-INT-10606", async () => {
  const { user } = await openPage("projects", { props: { projects: [] } });

  expect(screen.getByText(t("projects.none"))).toBeTruthy();
  await user.click(screen.getAllByRole("button", { name: t("projects.add") })[0]!);
  expect(await dialog(t("projects.add"))).toBeTruthy();
}));

test("a list of an inactive project names it as inactive", veridgerCase("PG_LEDGER_MCP-TC-INT-10607", async () => {
  const page = await sample("issues");
  const choice = page.props.choice as { projects: Project[] };
  const projects = choice.projects.map((one) => (one.id === "STUDIO" ? { ...one, active: false } : one));
  await openPage(withProps(page, { choice: { ...choice, projects } }));
  const name = choice.projects.find((one) => one.id === "STUDIO")!.displayName;

  expect(screen.getByRole("button", { name: new RegExp(`${name} \\(${t("projects.inactive")}\\)`) })).toBeTruthy();
}));

test("the attributes of a system definition are fixed, and a refused definition keeps its dialog", veridgerCase("PG_LEDGER_MCP-TC-INT-10608", async () => {
  const page = await sample("project-attributes");
  const { user, sent, answer } = await openPage(page);
  answer(refused(page, { formErrorDetail: "Check the marked fields below.", fieldErrors: { nameKo: "Required." } }));

  await rowAction(user, "kind", t("attrs.edit"));
  const form = await dialog(t("attrs.modal.editTitle"));
  expect((within(form).getByRole("textbox", { name: t("attrs.name") }) as HTMLInputElement).readOnly).toBe(true);
  expect((within(form).getByRole("combobox", { name: t("attrs.type") }) as HTMLSelectElement).disabled).toBe(true);
  expect((within(form).getByRole("combobox", { name: t("attrs.codeGroup") }) as HTMLSelectElement).disabled).toBe(true);
  await user.click(within(form).getByRole("button", { name: t("attrs.submit") }));

  await waitFor(() => expect(within(form).getByRole("textbox", { name: t("attrs.nameKo") }).getAttribute("aria-invalid")).toBe("true"));
  expect(sent[0]!.form).toMatchObject({ name: "kind", version: "0" });
}));

test("a definition is added from the head of the page", veridgerCase("PG_LEDGER_MCP-TC-INT-10609", async () => {
  const { user, sent } = await openPage("project-attributes");

  await headAction(user, t("attrs.modal.addTitle"));
  const form = await dialog(t("attrs.modal.addTitle"));
  await user.type(within(form).getByRole("textbox", { name: t("attrs.name") }), "owner_team");
  await user.click(within(form).getByRole("button", { name: t("attrs.submit") }));
  await waitFor(() => expect(sent).toHaveLength(1));
  expect(sent[0]!.form).toMatchObject({ name: "owner_team", version: "", type: "TEXT" });
}));

test("the projects and their attributes open on each device, also without definitions", veridgerCase("PG_LEDGER_MCP-TC-INT-10610", async () => {
  for (const device of ["desktop", "tablet", "phone"] as const) {
    for (const name of ["projects", "project-attributes"]) {
      await openPage(name, { device });
      expect(screen.getAllByRole("heading").length, `${name} on a ${device}`).toBeGreaterThan(0);
    }
    await openPage("project-attributes", { device, props: { definitions: [] } });
    expect(screen.getByText(t("common.noRows"))).toBeTruthy();
  }
}));

test("a list without an active project says to enable or add one", veridgerCase("PG_LEDGER_MCP-TC-INT-10611", async () => {
  for (const locale of ["en", "ko"]) {
    for (const name of ["issues", "specs", "tasks", "milestones"]) {
      const page = await sample(name);
      const choice = page.props.choice as object;
      await openPage(withProps(page, { choice: { ...choice, projects: [], selected: null, hasInactiveProjects: true } }), { app: { locale } });
      expect(screen.getByText(t("common.noActiveProject"))).toBeTruthy();
    }
  }
}));
