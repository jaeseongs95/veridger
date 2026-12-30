// SPDX-License-Identifier: AGPL-3.0-or-later
// The pages of an OAuth request: the public entry, the consent of the owner and the way back to the client.
import { screen, waitFor, within } from "@testing-library/react";
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { describe, expect, test } from "vitest";
import { t } from "@/lib/i18n";
import type { Device } from "@/lib/types";
import { closeDialog, dialog, openPage, type PageData, sample } from "./page";

veridgerKind("INT");

const SCOPES = ["read", "issue_create", "task_update", "verify", "test_sync"];
const PROVIDED = [
  { name: "view", scopes: ["read"] },
  { name: "author", scopes: ["read", "issue_create", "task_update"] },
  { name: "review", scopes: ["read", "issue_create", "verify"] },
];
const HOST = "assistant.example.com";

interface Project {
  id: string;
  displayName: string;
}

async function consent(extra: Record<string, unknown> = {}): Promise<PageData> {
  const page = await sample("oauth-consent");
  return { ...page, props: { ...page.props, scopes: SCOPES, providedPresets: PROVIDED, ...extra } };
}

const projectsOf = (page: PageData) => page.props.projects as Project[];
/** The line of a project, which tells what was chosen and opens the choice. */
const line = (name: string) => within(screen.getByRole("group", { name: "Permissions in this project" })).getByRole("button", { name: new RegExp(`^${name}`) });
const form = () => screen.getByRole<HTMLButtonElement>("button", { name: `Approve connection (${HOST})` }).form!;

async function choose(user: Awaited<ReturnType<typeof openPage>>["user"], name: string) {
  await user.click(line(name));
  return dialog(name);
}

test(
  "with many projects each one is a line that counts its choice, and the note and the projects come before a decision whose first button approves",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7797", async () => {
    const base = await consent();
    const six = Array.from({ length: 6 }, (_, at) => ({ ...projectsOf(base)[0]!, id: `P${at}`, displayName: `Project ${at}` }));
    await openPage(await consent({ projects: six }));
    for (const project of six) {
      expect(line(project.displayName).textContent).toContain(`0 of ${SCOPES.length} chosen`);
    }
    const note = screen.getByRole("textbox", { name: "Audit note (optional)" });
    expect(note.compareDocumentPosition(line("Project 0")) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    const submits = [...form().querySelectorAll<HTMLButtonElement>('button[type="submit"]')];
    expect(submits.map((one) => one.value)).toEqual(["approve", "deny"]);
    expect(line("Project 5").compareDocumentPosition(submits[0]!) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    const summary = `Approving lets ${(base.props.client as { clientName: string }).clientName} connect as the session author above, with the project permissions you chose; the browser then returns to ${HOST}.`;
    expect(document.getElementById(submits[0]!.getAttribute("aria-describedby")!)!.textContent).toBe(summary);

    await openPage(await consent({ projects: six }), { app: { locale: "ko" } });
    for (const project of six) expect(screen.getByRole("button", { name: new RegExp(`^${project.displayName}`) }).textContent).toContain(`0/${SCOPES.length}개 선택`);
    const korean = [...document.querySelectorAll<HTMLButtonElement>('#oauth-consent-form button[type="submit"]')];
    expect(korean.map((one) => one.value)).toEqual(["approve", "deny"]);
    expect(document.getElementById(korean[0]!.getAttribute("aria-describedby")!)!.textContent).toContain(`${HOST}(으)로 돌아갑니다.`);
  }),
);

test(
  "the forms name the choice as it is made: the provided preset that is exactly the checked permissions, their number, or none",
  veridgerCase("PG_LEDGER_MCP-TC-INT-9748", async () => {
    const run = async (scope: HTMLElement, user: Awaited<ReturnType<typeof openPage>>["user"]) => {
      const line = () => within(scope).getAllByRole("status", { hidden: true })[0]!.textContent;
      const press = async (name: RegExp) => {
        await user.click(within(scope).getByRole("button", { name }));
        return line();
      };
      const sync = () => within(scope).getByRole("checkbox", { name: /^Manage and sync test cases/ });
      expect(line()).toBe("Chosen: no permission");
      expect(await press(/^Author/)).toBe("Chosen: Author");
      expect(await press(/^Review/)).toBe("Chosen: Review");
      expect(await press(/^View/)).toBe("Chosen: View");
      await user.click(sync());
      expect(line()).toBe("Chosen: Custom · 2");
      await user.click(sync());
      expect(line()).toBe("Chosen: View");
      expect(await press(/^Clear all/)).toBe("Chosen: no permission");
    };
    const grants = await sample("grants");
    let opened = await openPage(grants, { props: { scopes: SCOPES, providedPresets: PROVIDED } });
    await opened.user.click(screen.getByRole("button", { name: "Give permission" }));
    const form = await dialog("Grant session access");
    // the grant form keeps the permissions on a tab of their own
    await opened.user.click(within(form).getByRole("tab", { name: /^Scopes/ }));
    await run(form, opened.user);

    const page = await consent();
    opened = await openPage(page);
    await run(await choose(opened.user, projectsOf(page)[0]!.displayName), opened.user);
  }),
);

test(
  "saving the choice of a project as a preset sends everything typed and chosen along, and Enter in the name sends that form, not the approval",
  veridgerCase("PG_LEDGER_MCP-TC-INT-9750", async () => {
    const page = await consent();
    const project = projectsOf(page)[0]!;
    const { user } = await openPage(page);
    await user.type(screen.getByRole("textbox", { name: "Audit note (optional)" }), "typed note");
    const { name } = await openNewPreset(user, project.displayName);
    const sentForms: [HTMLFormElement, FormData][] = [];
    const listen = (event: Event) => {
      event.preventDefault();
      sentForms.push([event.target as HTMLFormElement, new FormData(event.target as HTMLFormElement, (event as SubmitEvent).submitter)]);
    };
    document.addEventListener("submit", listen);
    await user.type(name, "From the consent{Enter}");
    document.removeEventListener("submit", listen);
    expect(sentForms).toHaveLength(1);
    const [sentForm, fields] = sentForms[0]!;
    expect(sentForm).toBe(name.form);
    expect(sentForm.method).toBe("post");
    expect(sentForm.getAttribute("action")).toBe("/oauth/authorize/consent");
    expect(fields.getAll("decision")).toEqual(["preset"]);
    expect(fields.get("presetName")).toBe("From the consent");
    expect(fields.get("presetProject")).toBe(project.id);
    expect(fields.getAll("projectScopes")).toEqual([`${project.id}:read`]);
    expect(fields.get("note")).toBe("typed note");
    expect(fields.getAll("_csrf")).toEqual(["csrf-token"]);
  }),
);

test(
  "the buttons that the consent page repeats for each project name their project to a screen reader",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10504", async () => {
    const page = await consent();
    const { user } = await openPage(page);
    for (const { displayName } of projectsOf(page)) {
      const scope = await choose(user, displayName);
      for (const action of ["Select all", "Clear all", "Save current selection as preset"]) {
        expect(within(scope).getByRole("button", { name: `${action}: ${displayName}` })).toBeTruthy();
      }
      await closeDialog(user);
    }
  }),
);

test("the consent form is sent by the browser with the request, the author, the note and the chosen permissions", veridgerCase("PG_LEDGER_MCP-TC-INT-10533", async () => {
  const page = await consent();
  const project = projectsOf(page)[0]!;
  const { user } = await openPage(page);
  const chosen = await choose(user, project.displayName);
  await user.click(within(chosen).getByRole("checkbox", { name: /^Read project/ }));
  await closeDialog(user);
  const fields = new FormData(form());
  expect(fields.get("consentId")).toBe((page.props.consentForm as { consentId: string }).consentId);
  expect(fields.get("handoffMode")).toBe("page");
  expect(fields.getAll("projectScopes")).toEqual([`${project.id}:read`]);
  const revoke = screen.getByRole("link", { name: "Take permissions away on Session grants (opens a new tab)" });
  expect(revoke.getAttribute("target")).toBe("_blank");
}));

test("a refused consent keeps the choice and its count, and describes the author field by its error", veridgerCase("PG_LEDGER_MCP-TC-INT-10534", async () => {
  const base = await consent();
  const [first, second] = projectsOf(base);
  const kept = { ...(base.props.consentForm as object), author: "local:wrong", selectedProjectScopes: [`${first!.id}:read`] };
  await openPage(await consent({ consentForm: kept, formErrorDetail: "Some entries need a change.", fieldErrors: { author: "The session author ID must start with oauth:." } }));
  expect(line(first!.displayName).textContent).toContain(`1 of ${SCOPES.length} chosen`);
  expect(line(second!.displayName).textContent).toContain(`0 of ${SCOPES.length} chosen`);
  expect(new FormData(form()).getAll("projectScopes")).toEqual([`${first!.id}:read`]);
  const author = screen.getByRole<HTMLInputElement>("textbox", { name: "Session author ID" });
  expect(author.value).toBe("local:wrong");
  expect(author.getAttribute("aria-invalid")).toBe("true");
  expect(document.getElementById(author.getAttribute("aria-describedby")!.split(" ")[0]!)!.textContent).toBe("The session author ID must start with oauth:.");
}));

test("a refused preset of the consent page opens its dialog again with the name and its error", veridgerCase("PG_LEDGER_MCP-TC-INT-10535", async () => {
  const page = await consent();
  await openPage(await consent({ consentPreset: { name: "Taken", project: projectsOf(page)[0]!.id }, formErrorDetail: "Could not save the preset.", fieldErrors: { presetName: "The name is taken." } }));
  const asked = await dialog("New permission preset");
  expect(within(asked).getByRole<HTMLInputElement>("textbox", { name: "Preset name" }).value).toBe("Taken");
  expect(within(asked).getByText("The name is taken.")).toBeTruthy();
}));

test("without a project the consent page says so and can still be approved", veridgerCase("PG_LEDGER_MCP-TC-INT-10536", async () => {
  await openPage(await consent({ projects: [] }));
  expect(screen.getByText(/No active projects exist yet/)).toBeTruthy();
  expect(form()).toBeTruthy();
}));

const request = async (component: string, props: Record<string, unknown>): Promise<PageData> => {
  const page = await consent();
  const { client, redirectUri, redirectHost, resourceUri, requestedScopes } = page.props;
  return { component, url: "/oauth/authorize", props: { client, redirectUri, redirectHost, resourceUri, requestedScopes, ...props } };
};

describe.each<Device>(["desktop", "tablet", "phone"])("on a %s", (device) => {
  test("the public entry page warns of a self-registered client only, shows where the answer goes and leads on by a full load", veridgerCase("PG_LEDGER_MCP-TC-INT-10537", async () => {
    const page = await request("oauth-entry", { consentHref: "/oauth/authorize/consent?client_id=x" });
    await openPage(page, { device, app: { signedIn: false } });
    expect(screen.getByText(HOST)).toBeTruthy();
    expect(screen.queryByText(/registered itself with this server/)).toBeNull();
    expect(screen.getByRole("link", { name: "Continue to review permissions" }).getAttribute("href")).toBe("/oauth/authorize/consent?client_id=x");
    await openPage({ ...page, props: { ...page.props, client: { ...(page.props.client as object), registrationKind: "DCR" } } }, { device });
    expect(screen.getByText(/registered itself with this server/)).toBeTruthy();
  }));

  test("the page after an approval goes back to the client at once and keeps a link for it", veridgerCase("PG_LEDGER_MCP-TC-INT-10538", async () => {
    await openPage({ component: "oauth-ready", url: "/oauth/ready", props: { completeHref: "#done" } }, { device });
    await waitFor(() => expect(location.hash).toBe("#done"));
    expect(screen.getByRole("link", { name: "Return to client" }).getAttribute("href")).toBe("#done");
  }));
});

test(
  "the dialog that names a new preset asks before it closes over a typed name",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10666", async () => {
    const page = await consent();
    const project = projectsOf(page)[0]!;
    const { user } = await openPage(page);
    const { asked, name } = await openNewPreset(user, project.displayName);
    await user.type(name, "Not saved yet");

    for (const leave of [() => user.keyboard("{Escape}"), () => user.click(within(asked).getByRole("button", { name: "Cancel" }))]) {
      await leave();
      const question = await screen.findByRole("alertdialog");
      await user.click(within(question).getByRole("button", { name: t("modal.dirtyKeep") }));
      await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
      expect(name.value).toBe("Not saved yet");
    }
  }),
);

/** Opens the dialog that saves the choice of a project as a preset, and gives it with its name field. */
async function openNewPreset(user: Awaited<ReturnType<typeof openPage>>["user"], project: string) {
  const chosen = await choose(user, project);
  await user.click(within(chosen).getByRole("button", { name: /^View/ }));
  await user.click(within(chosen).getByRole("button", { name: `Save current selection as preset: ${project}` }));
  const asked = await dialog("New permission preset");
  return { asked, name: within(asked).getByRole<HTMLInputElement>("textbox", { name: "Preset name" }) };
}
