// SPDX-License-Identifier: AGPL-3.0-or-later
// The tags of the test cases: the list of the tags and the tags to choose on a case, used with the keyboard.
import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { dialog, type Opened, openPage, type PageData, sample } from "./page";

veridgerKind("INT");

const withProps = (page: PageData, props: Record<string, unknown>): PageData => ({ ...page, props: { ...page.props, ...props } });

const tag = (code: string, name: string, state = "ACTIVE") => ({ code, name, state, version: 0, renameOperationKey: `rename-${code}`, stateOperationKey: `state-${code}` });
const newTag = (changes: Record<string, unknown> = {}) => ({ code: null, name: null, operationKey: "key-new", failed: false, codeTaken: false, nameTaken: false, ...changes });

/** Moves the focus with the Tab key alone until it is on the element: with Shift when the element stands before the focus. */
async function tabTo(user: Opened["user"], element: () => HTMLElement) {
  const target = element();
  const shift = !!(document.activeElement!.compareDocumentPosition(target) & Node.DOCUMENT_POSITION_PRECEDING);
  for (let step = 0; step < 80 && document.activeElement !== target; step += 1) await user.tab({ shift });
  expect(document.activeElement).toBe(element());
}

async function tagsPage() {
  return withProps(await sample("tests"), { tags: [], newTag: newTag(), renameTag: null, tagsOpen: false });
}

const adding = (box: HTMLElement) => ({
  code: () => within(box).getByRole("textbox", { name: "Code" }) as HTMLInputElement,
  // the form that adds a tag stands before the list, so its name field is the first one
  name: () => within(box).getAllByRole("textbox", { name: "Name" })[0] as HTMLInputElement,
});

test(
  "the owner adds, renames and retires a tag with the keyboard alone: a refused form puts the focus on the input that is wrong with the typed text kept, and a retired tag is told",
  veridgerCase("PG_LEDGER_MCP-TC-INT-9782", async () => {
    const page = await tagsPage();
    const { user, sent, answer } = await openPage(page);

    await tabTo(user, () => screen.getByRole("button", { name: "Manage tags" }));
    await user.keyboard("{Enter}");
    const box = await dialog("Test case tags");
    expect(box.contains(document.activeElement)).toBe(true);
    const form = adding(box);

    await tabTo(user, form.code);
    await user.keyboard("SMOKE");
    await tabTo(user, form.name);
    await user.keyboard("Smoke test");
    const added = withProps(page, { tags: [tag("SMOKE", "Smoke test")], newTag: newTag({ operationKey: "key-next" }), flashKey: "tests.tags.created", flashArgs: ["SMOKE"] });
    answer(() => ({ page: added }));
    await user.keyboard("{Enter}");
    await waitFor(() => expect(within(box).getByRole("status").textContent).toBe("Tag SMOKE added."));
    expect(sent[0]).toMatchObject({ method: "POST", url: "/tests/tags", form: { code: "SMOKE", name: "Smoke test", project: "STUDIO", operationKey: "key-new" } });
    const listed = () => within(within(box).getByRole("region", { name: "Tags" })).getByRole("listitem");
    expect(listed().textContent).toContain("Smoke test");
    expect(listed().textContent).toContain("SMOKE");
    expect(listed().textContent).toContain("Active");
    expect(adding(box).code().value).toBe("");
    // the form that was sent is replaced, and the person is still in the dialog
    await waitFor(() => expect(box.contains(document.activeElement)).toBe(true));

    // a name that another tag has
    const refused = withProps(added, {
      flashKey: null,
      newTag: newTag({ operationKey: "key-next", code: "OTHER", name: "Slow test", failed: true, nameTaken: true }),
      dialogRefused: true,
      formErrorCode: "DUPLICATE_KEY",
      formErrorDetail: "A tag like this exists.",
      fieldErrors: { name: "taken" },
    });
    answer(() => ({ status: 409, page: refused }));
    await tabTo(user, adding(box).code);
    await user.keyboard("OTHER");
    await tabTo(user, adding(box).name);
    await user.keyboard("Slow test{Enter}");
    await waitFor(() => expect(adding(box).name().getAttribute("aria-invalid")).toBe("true"));
    expect(adding(box).code().value).toBe("OTHER");
    expect(adding(box).name().value).toBe("Slow test");
    expect(adding(box).code().getAttribute("aria-invalid")).toBeNull();
    expect((adding(box).name().getAttribute("aria-describedby") ?? "").split(" ").map((id) => document.getElementById(id)?.textContent)).toContain(
      "This project already has a tag with this name.",
    );
    const focusAfterRefusal = document.activeElement;
    const wrongInput = adding(box).name();

    // rename, by the keyboard
    await tabTo(user, () => within(box).getByRole("button", { name: "Rename: Smoke test" }));
    await user.keyboard("{Enter}");
    const rename = () => within(listed()).getByRole("textbox", { name: "Name" }) as HTMLInputElement;
    await tabTo(user, rename);
    await user.clear(rename());
    const renamed = withProps(added, { flashKey: "tests.tags.renamed", flashArgs: ["SMOKE"], tags: [tag("SMOKE", "Quick check")], newTag: newTag({ operationKey: "key-third" }) });
    answer(() => ({ page: renamed }));
    await user.keyboard("Quick check{Enter}");
    await waitFor(() => expect(listed().textContent).toContain("Quick check"));
    await waitFor(() => expect(box.contains(document.activeElement)).toBe(true));
    expect(sent[2]).toMatchObject({ method: "POST", url: "/tests/tags/rename", form: { code: "SMOKE", name: "Quick check", expectedVersion: "0", operationKey: "rename-SMOKE" } });

    const retired = withProps(renamed, { flashKey: "tests.tags.retired", tags: [tag("SMOKE", "Quick check", "RETIRED")] });
    answer(() => ({ page: retired }));
    await tabTo(user, () => within(box).getByRole("button", { name: "Retire: Quick check" }));
    await user.keyboard(" ");
    await waitFor(() => expect(within(box).getByRole("status").textContent).toBe("Tag SMOKE retired."));
    expect(sent[3]).toMatchObject({ method: "POST", url: "/tests/tags/state", form: { code: "SMOKE", state: "RETIRED" } });
    expect(listed().textContent).toContain("Retired");
    expect(within(box).getByRole("button", { name: "Use again: Quick check" })).toBeDefined();

    await user.keyboard("{Escape}");
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await waitFor(() => expect(document.activeElement).toBe(screen.getByRole("button", { name: "Manage tags" })));

    // a refused form takes the focus to what is wrong
    expect(focusAfterRefusal, "the focus after a name that is taken").toBe(wrongInput);
  }),
);

test("a code that is taken is told at the code, and the typed text stays", veridgerCase("PG_LEDGER_MCP-TC-INT-10639", async () => {
  const page = await tagsPage();
  const refused = withProps(page, {
    tagsOpen: true,
    dialogRefused: true,
    newTag: newTag({ code: "SLOW", name: "Other", failed: true, codeTaken: true }),
    formErrorCode: "DUPLICATE_KEY",
    formErrorDetail: "A tag like this exists.",
  });
  await openPage(refused);

  const box = await dialog("Test case tags");
  const code = adding(box).code();
  expect(code.value).toBe("SLOW");
  expect(code.getAttribute("aria-invalid")).toBe("true");
  expect(within(box).getByText("This project already has a tag with this code.")).toBeDefined();
  expect(within(box).getByRole("alert").textContent).toContain("A tag like this exists.");
  expect(within(box).getByText("This project has no tags yet. Add the first one above, and it can be chosen on a test case.")).toBeDefined();
}));

const many = Array.from({ length: 300 }, (_, index) => {
  const number = String(index).padStart(3, "0");
  return { code: `T${number}`, name: `시험 묶음 ${number}`, retired: false, chosen: index === 250 };
});

async function casePage() {
  const page = await sample("test-case");
  const editForm = { ...(page.props.editForm as object), tags: ["T250"] };
  // the server puts the chosen tags first
  return withProps(page, { tagChoices: [many[250]!, ...many.filter((one) => !one.chosen)], editForm });
}

const looks = [
  { locale: "en", device: "desktop", before: "1 chosen, 300 of 300 shown", after: "2 chosen, 10 of 300 shown" },
  { locale: "ko", device: "phone", before: "1개 선택, 300개 중 300개 표시", after: "2개 선택, 300개 중 10개 표시" },
] as const;

test(
  "among some hundred tags the owner finds one by name and chooses it with the keyboard: the search sends nothing and is no edit, a Korean syllable that is being composed narrows nothing yet, and the focus goes back to the button of the dialog",
  veridgerCase("PG_LEDGER_MCP-TC-INT-9783", async () => {
    const results: { composing: number; asked: boolean }[] = [];
    for (const look of looks) {
      const { user, sent } = await openPage(await casePage(), { device: look.device, app: { locale: look.locale } });
      const edit = () => screen.getByRole("button", { name: t("tests.cases.edit") });
      await tabTo(user, edit);
      await user.keyboard("{Enter}");
      const box = () => screen.getByRole("dialog", { name: t("tests.cases.edit") });
      await waitFor(() => expect(box()).toBeDefined());
      const count = () => within(box()).getByRole("status").textContent;
      const boxes = () => within(box()).getAllByRole("checkbox") as HTMLInputElement[];
      const search = () => within(box()).getByRole("textbox", { name: t("tests.cases.tagsSearch") }) as HTMLInputElement;
      expect(count()).toBe(look.before);
      expect(boxes()[0]!.closest("label")!.textContent).toContain("T250");

      search().focus();
      fireEvent.compositionStart(search());
      fireEvent.change(search(), { target: { value: "ㅁ" } });
      const composing = boxes().length;
      fireEvent.change(search(), { target: { value: "묶음 29" } });
      fireEvent.compositionEnd(search());
      await user.keyboard("{Enter}");
      expect(boxes()).toHaveLength(10);
      expect(sent).toHaveLength(0);

      await user.keyboard("{Escape}");
      await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
      expect(screen.queryByRole("alertdialog"), "a search alone is no unsaved edit").toBeNull();
      await waitFor(() => expect(document.activeElement).toBe(edit()));
      await user.keyboard("{Enter}");
      await waitFor(() => expect(count()).toBe(look.before));
      expect(boxes()).toHaveLength(300);

      await tabTo(user, search);
      await user.keyboard("t29");
      await tabTo(user, () => boxes()[0]!);
      await user.keyboard(" ");
      expect(boxes()[0]!.checked).toBe(true);
      expect(count()).toBe(look.after);

      await tabTo(user, () => within(box()).getByRole("button", { name: t("common.save") }));
      await user.keyboard("{Enter}");
      await waitFor(() => expect(sent).toHaveLength(1));
      expect(sent[0]!.url).toBe("/tests/STUDIO-TC-UNIT-0004/edit");
      expect(sent[0]!.form.tags).toEqual(["T250", "T290"]);

      // a chosen tag is an edit that is not thrown away without a question
      await openPage(await casePage(), { device: look.device, app: { locale: look.locale } });
      await user.click(edit());
      await waitFor(() => expect(box()).toBeDefined());
      await user.click(boxes()[1]!);
      await user.keyboard("{Escape}");
      results.push({ composing, asked: screen.queryByRole("alertdialog") !== null || screen.queryByRole("dialog", { name: t("tests.cases.edit") }) !== null });
    }
    expect(results.map((one) => one.composing), "shown while a syllable is composed").toEqual([300, 300]);
    expect(results.map((one) => one.asked), "a chosen tag is an unsaved edit").toEqual([true, true]);
  }),
);
