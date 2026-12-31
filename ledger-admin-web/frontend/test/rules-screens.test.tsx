// SPDX-License-Identifier: AGPL-3.0-or-later
// The work rules: what the pages of rules ask, send and keep after a refusal.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { closeDialog, dialog, headAction, openPage, openRow, type PageData, rowAction, rowOf, sample, settled, withProps } from "./page";

veridgerKind("INT");

type Device = "desktop" | "tablet" | "phone";

const refused = (page: PageData, props: Record<string, unknown>, status = 400) => () => ({
  status,
  page: { ...page, props: { ...page.props, ...props } },
});

type Scoped = { ruleId: string; title: string; setCode: string; verNo: number };
const groupsOf = (page: PageData) =>
  page.props.ruleGroups as { setCode: string; setName: string; projectOwned: boolean; rules: Scoped[] }[];

test(
  "the permissions that need care are marked, and their warnings follow the provided sets and the check boxes, on the grants page and on the consent of an application",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7941", async () => {
    const scopes = ["read", "issue_create", "verify", "rule_publish", "rule_propose"];
    const providedPresets = [
      { name: "view", scopes: ["read"] },
      { name: "author", scopes: ["read", "issue_create"] },
    ];
    for (const name of ["grants", "oauth-consent"]) {
      const { user } = await openPage(name, { props: { scopes, providedPresets, presets: [] } });
      let area: HTMLElement;
      if (name === "grants") {
        await headAction(user, t("grants.grantNew"));
        area = await dialog();
        // the grant form keeps the permissions on a tab of their own; the consent shows them at once
        await user.click(within(area).getByRole("tab", { name: new RegExp(`^${t("grants.scopes")}`) }));
      } else {
        const project = (await sample(name)).props.projects as { id: string; displayName: string }[];
        await user.click(screen.getByText(project[0]!.displayName));
        area = await dialog(project[0]!.displayName);
      }
      const box = (token: string) =>
        within(area)
          .getAllByRole("checkbox")
          .find((one) => (one as HTMLInputElement).value.split(":").pop() === token) as HTMLInputElement;
      const checked = () => scopes.filter((token) => box(token).checked);
      const provided = () => within(within(area).getByRole("group", { name: t("grants.preset.provided") }));
      const press = (preset: string) => user.click(provided().getByRole("button", { name: new RegExp(`^${label("preset", preset)}`) }));
      const all = () => user.click(within(area).getByRole("button", { name: (name) => name.startsWith(t("grants.preset.all")) }));
      const warned = () =>
        [t("grants.warning.rulePublish.title"), t("grants.warning.rulePropose.title")].map(
          (title) => within(area).queryByText(title) !== null,
        );

      for (const token of ["verify", "rule_publish", "rule_propose"])
        expect(within(box(token).closest("label")!).getByText(t("grants.scope.sensitive"))).toBeTruthy();
      expect(within(box("read").closest("label")!).queryByText(t("grants.scope.sensitive"))).toBeNull();

      await all();
      await press("author");
      expect(warned()).toEqual([false, false]);
      await press("view");
      expect(checked()).toEqual(["read"]);

      await user.click(box("rule_publish"));
      expect(warned()).toEqual([true, false]);
      expect(within(area).getByText(t("grants.warning.rulePublish.body"))).toBeTruthy();
      await user.click(box("rule_propose"));
      expect(warned()).toEqual([true, true]);

      await user.click(within(area).getByRole("button", { name: (name) => name.startsWith(t("grants.preset.none")) }));
      expect(checked()).toEqual([]);
      expect(warned()).toEqual([false, false]);
      await all();
      expect(checked()).toEqual(scopes);
      expect(warned()).toEqual([true, true]);
    }
  }),
);

test(
  "the text of a proposal is shown as text and runs nothing, under a mark that an agent wrote it",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10612", async () => {
    const page = await sample("rules-proposals");
    const pending = page.props.pendingProposals as Record<string, unknown>[];
    const attack = '<img src="x" onerror="window.__ran = true">';
    const { user } = await openPage(
      withProps(page, { pendingProposals: [{ ...pending[0], body: attack, reason: "<script>window.__ran = true</script>" }] }),
    );
    const [row] = screen.getAllByText(pending[0]!.proposalId as string);
    await openRow(
      user,
      within(row!.closest("tr")!)
        .getAllByRole("button")
        .find((one) => one.getAttribute("aria-haspopup") === "dialog")!.textContent!,
    );

    expect(screen.getByText(t("rules.proposal.agentAuthored"))).toBeTruthy();
    expect(document.body.textContent).toContain(attack);
    expect(document.body.textContent).toContain("<script>window.__ran = true</script>");
    expect(document.querySelector("img[onerror], #app script")).toBeNull();
    expect((window as { __ran?: boolean }).__ran).toBeUndefined();
  }),
);

test(
  "a rule of a shared set is read on the page of a project without an edit, with the way to its set",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10613", async () => {
    const page = await sample("rules");
    const shared = groupsOf(page).find((group) => !group.projectOwned)!;
    const rule = shared.rules[0]!;
    const { user } = await openPage(page);

    await user.click(screen.getByRole("button", { name: rule.title }));
    // the title names the rule; its id and version stand under it
    const view = await dialog(rule.title);
    expect(view.textContent).toContain(`${rule.ruleId} v${rule.verNo}`);
    expect(within(view).queryByRole("button", { name: t("common.edit") })).toBeNull();
    expect(within(view).queryByRole("button", { name: t("rules.draft.retire") })).toBeNull();
    expect(within(view).getByRole("link", { name: shared.setName }).getAttribute("href")).toBe(`/rule-sets/${shared.setCode}`);
  }),
);

test(
  "a refused new rule opens its form again with what was typed, and a form opened anew is empty",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10614", async () => {
    const page = await sample("rules");
    const typed = {
      title: "Typed title",
      body: "Typed body",
      level: "MUST",
      role: "ALL",
      kindCode: "QUALITY",
      phases: ["GENERAL"],
      sortOrder: 10,
    };
    const { user } = await openPage(withProps(page, { addDraft: typed, formErrorDetail: "Refused." }));

    const again = await dialog(t("rules.draft.addTitle"));
    expect((within(again).getByRole("textbox", { name: t("col.title") }) as HTMLInputElement).value).toBe("Typed title");
    expect((within(again).getByRole("textbox", { name: t("rules.field.body") }) as HTMLTextAreaElement).value).toBe("Typed body");

    await openPage(page);
    await headAction(user, t("rules.draft.addTitle"));
    const fresh = await dialog(t("rules.draft.addTitle"));
    expect((within(fresh).getByRole("textbox", { name: t("col.title") }) as HTMLInputElement).value).toBe("");
  }),
);

test(
  "a rule form sends the rule at once or into the drafts, and stays open with the refused input marked",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10615", async () => {
    const page = await sample("rules");
    const { user, sent, answer } = await openPage(page);
    answer(refused(page, { formErrorDetail: "Some entries need a change.", fieldErrors: { body: "Say what the rule is." } }));

    await headAction(user, t("rules.draft.addTitle"));
    const form = await dialog(t("rules.draft.addTitle"));
    await user.type(within(form).getByRole("textbox", { name: t("col.title") }), "A rule");
    await user.click(within(form).getByRole("button", { name: t("rules.draft.apply") }));

    await waitFor(() =>
      expect(
        within(form)
          .getByRole("textbox", { name: t("rules.field.body") })
          .getAttribute("aria-invalid"),
      ).toBe("true"),
    );
    expect(within(form).getByText("Say what the rule is.")).toBeTruthy();
    expect(sent[0]!.form.collect).toBeUndefined();
    expect(sent[0]!.form).toMatchObject({
      action: "ADD",
      title: "A rule",
      operationKey: page.props.addDraftKey,
      expectedDraftRev: String(page.props.draftRev),
    });

    await settled();
    await user.click(within(form).getByRole("button", { name: t("rules.draft.save") }));
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1]!.form.collect).toBe("true");
  }),
);

/** What a popup of a proposal is named by: its own title, else the title of the rule that it changes. */
function proposalName(page: PageData, proposal: { proposalId: string }) {
  const full = proposal as { proposalId: string; title?: string | null; targetRuleId?: string | null };
  const rules = page.props.publishedRules as Record<string, { title: string }>;
  return full.title ?? (full.targetRuleId ? (rules[full.targetRuleId]?.title ?? full.targetRuleId) : full.proposalId);
}

test(
  "a rule is changed and retired from the menu of its row",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10616", async () => {
    const page = await sample("rules");
    const own = groupsOf(page).find((group) => group.projectOwned)!;
    const rule = own.rules[0]!;
    const { user, sent } = await openPage(page);
    // the rules of the project are in a tab of their own
    await user.click(screen.getByRole("tab", { name: new RegExp(`^${t("rules.group.project")}`) }));

    await rowAction(user, rule.ruleId, t("common.edit"));
    await dialog(`${t("common.edit")}: ${rule.title}`);
    await user.keyboard("{Escape}");
    await rowAction(user, rule.ruleId, t("rules.draft.retire"));
    const retire = await dialog(`${t("rules.draft.retire")}: ${rule.title}`);
    await user.click(within(retire).getByRole("button", { name: t("rules.draft.applyRetire") }));

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.form).toMatchObject({ action: "RETIRE", ruleId: rule.ruleId });
  }),
);

test(
  "a gathered change is discarded only after it is confirmed",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10617", async () => {
    const page = await sample("rules");
    const draft = (page.props.drafts as { ruleId: string }[])[0]!;
    const { user, sent } = await openPage("rules-publish");

    await rowAction(user, draft.ruleId, t("rules.draft.discard"));
    const asked = await screen.findByRole("alertdialog");
    expect(sent).toHaveLength(0);
    await user.click(within(asked).getByRole("button", { name: t("rules.draft.discardConfirmBtn") }));

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toContain("/drafts/delete");
    expect(sent[0]!.form).toEqual({ ruleId: draft.ruleId, expectedDraftRev: String((await sample("rules-publish")).props.draftRev) });
  }),
);

test(
  "the note of a refused decision stays only in the form that sent it",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10618", async () => {
    const page = await sample("rules-proposals");
    const proposal = (page.props.pendingProposals as { proposalId: string; reason: string }[])[0]!;
    const { user } = await openPage(
      withProps(page, {
        refusedDecision: { proposalId: proposal.proposalId, decision: "REJECT", reason: "My note of rejection", expectedDraftRev: 1 },
        formErrorDetail: "Refused.",
      }),
    );

    const reject = await dialog(`${t("rules.proposal.reject")}: ${proposalName(page, proposal)}`);
    expect((within(reject).getByRole("textbox", { name: t("rules.proposal.rejectReason") }) as HTMLInputElement).value).toBe(
      "My note of rejection",
    );
    await closeDialog(user);
    await rowAction(user, proposal.proposalId, t("rules.proposal.approve"));
    const approve = await dialog(`${t("rules.proposal.approve")}: ${proposalName(page, proposal)}`);
    expect((within(approve).getByRole("textbox", { name: t("rules.proposal.acceptReason") }) as HTMLTextAreaElement).value).toBe(
      proposal.reason,
    );
  }),
);

test(
  "an approval starts with the reason of the proposal, takes effect or goes to the drafts, and a rejection is sent with its note",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10619", async () => {
    const page = await sample("rules-proposals");
    const proposal = (page.props.pendingProposals as { proposalId: string; reason: string }[])[0]!;
    const { user, sent, answer } = await openPage(page);
    answer(refused(page, { formErrorDetail: "A draft stands against it.", formErrorCode: "DRAFT_EXISTS" }, 409));

    await rowAction(user, proposal.proposalId, t("rules.proposal.approve"));
    const approve = await dialog();
    expect((within(approve).getByRole("textbox", { name: t("rules.proposal.acceptReason") }) as HTMLTextAreaElement).value).toBe(
      proposal.reason,
    );
    await user.click(within(approve).getByRole("button", { name: t("rules.proposal.apply") }));
    await waitFor(() => expect(within(approve).getByRole("link", { name: t("rules.proposal.showDrafts") })).toBeTruthy());
    await settled();
    await user.click(within(approve).getByRole("button", { name: t("rules.proposal.accept") }));
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent.map((one) => one.form.decision)).toEqual(["APPLY", "ACCEPT"]);
    await settled();
    await user.keyboard("{Escape}");
    await user.click(await screen.findByRole("button", { name: t("modal.dirtyDiscard") }));

    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await rowAction(user, proposal.proposalId, t("rules.proposal.reject"));
    const reject = await dialog(`${t("rules.proposal.reject")}: ${proposalName(page, proposal)}`);
    await user.type(within(reject).getByRole("textbox", { name: t("rules.proposal.rejectReason") }), "Not a rule of ours");
    await user.click(within(reject).getByRole("button", { name: t("rules.proposal.reject") }));
    await waitFor(() => expect(sent).toHaveLength(3));
    expect(sent[2]!.form).toMatchObject({ decision: "REJECT", reason: "Not a rule of ours" });
  }),
);

test(
  "a publication refused because the drafts changed keeps its dialog, says so and offers to load the page anew",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10620", async () => {
    const page = await sample("rules-publish");
    const { user, sent, answer } = await openPage(page);
    answer(refused(page, { formErrorDetail: "Changed.", formOutdated: true }, 409));

    await user.click(screen.getByRole("button", { name: t("rules.publish.submit") }));
    const publish = await dialog(t("rules.publish.submit"));
    await user.type(within(publish).getByRole("textbox", { name: t("rules.publish.reason") }), "A reason for it");
    await user.click(within(publish).getByRole("button", { name: t("rules.publish.submit") }));

    await waitFor(() => expect(within(publish).getByText(t("rules.publish.outdated"))).toBeTruthy());
    expect(within(publish).getByRole("button", { name: t("ui.reload") })).toBeTruthy();
    expect(sent[0]!.form).toMatchObject({ reason: "A reason for it", expectedDraftRev: String(page.props.draftRev) });
  }),
);

test(
  "a publication that would change nothing is not offered",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10621", async () => {
    const page = await sample("rules-publish");
    await openPage(withProps(page, { preview: { ...(page.props.preview as object), noChange: true } }));

    expect(screen.getByText(t("rules.publish.nothing"))).toBeTruthy();
    expect(screen.queryByRole("button", { name: t("rules.publish.submit") })).toBeNull();
  }),
);

test(
  "an earlier revision is brought back only after it is confirmed",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10622", async () => {
    // the latest revision is the one in effect, so only an earlier one can be brought back
    const sampled = await sample("rules-revisions");
    const revisions = sampled.props.revisions as { revNo: number }[];
    const page = withProps(sampled, { revisions: [{ ...revisions[0]!, revNo: 2 }, ...revisions] });
    const { user, sent } = await openPage(page);

    expect(within(rowOf("2")).queryByRole("button", { name: t("ui.more") })).toBeNull();
    await rowAction(user, "1", t("rules.revisions.revertAction"));
    const asked = await screen.findByRole("alertdialog");
    await user.click(within(asked).getByRole("button", { name: t("rules.revisions.revertConfirmBtn") }));

    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toContain("/revert");
    expect(sent[0]!.form).toEqual({ revNo: "1", expectedDraftRev: String(page.props.draftRev) });
  }),
);

test(
  "the followed sets are linked, ordered with what the page showed, and unlinked",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10623", async () => {
    const page = await sample("rules");
    const linked = [
      { setCode: "STYLE", name: "Style", sortOrder: 10 },
      { setCode: "TONE", name: "Tone", sortOrder: 20 },
    ];
    const order = { orderedCodes: "STYLE,TONE", shown: "as-shown" };
    const { user, sent } = await openPage(
      withProps(page, { linkedSets: linked, setOrderForm: order, availableSharedSets: [{ setCode: "MORE", name: "More" }] }),
    );
    await user.click(screen.getByRole("tab", { name: new RegExp(`^${t("rules.group.linked")}`) }));

    await user.click(screen.getByRole("button", { name: t("rules.linkedSets.reorderOpen") }));
    await user.click(within(await dialog()).getByRole("button", { name: t("rules.linkedSets.reorderBtn") }));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.form).toEqual(order);
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    await user.click(screen.getByRole("button", { name: t("rules.linkedSets.linkBtn") }));
    await user.click(within(await dialog()).getByRole("button", { name: t("rules.linkedSets.linkBtn") }));
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent[1]!.form).toMatchObject({ setCode: "MORE", operationKey: page.props.linkSetKey });
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    await user.click(screen.getByRole("button", { name: `${t("rules.linkedSets.unlink")}: TONE` }));
    // a set stops applying only once it is confirmed
    expect(sent).toHaveLength(2);
    await user.click(
      within(await screen.findByRole("alertdialog", { name: t("rules.linkedSets.unlinkTitle") })).getByRole("button", {
        name: t("rules.linkedSets.unlink"),
      }),
    );
    await waitFor(() => expect(sent).toHaveLength(3));
    expect(sent[2]!.form).toEqual({ setCode: "TONE" });
  }),
);

test(
  "the name of a shared set is sent with what was shown, and its dialog stays open when it is refused",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10624", async () => {
    const page = await sample("rule-set");
    const { user, sent, answer } = await openPage(page);
    answer(refused(page, { formErrorDetail: "Changed.", fieldErrors: { setName: "Taken." } }, 409));

    await headAction(user, t("rules.sets.renameBtn"));
    const rename = await dialog(t("rules.sets.renameBtn"));
    await user.click(within(rename).getByRole("button", { name: t("rules.sets.renameBtn") }));

    await waitFor(() =>
      expect(
        within(rename)
          .getByRole("textbox", { name: t("rules.sets.name") })
          .getAttribute("aria-invalid"),
      ).toBe("true"),
    );
    expect(sent[0]!.form.shown).toBe((page.props.renameSetForm as { shown: string }).shown);
  }),
);

test(
  "whether every project follows a set is changed with a reason, and its dialog stays open when it is refused",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10625", async () => {
    const page = await sample("rule-set");
    const { user, sent, answer } = await openPage(page);
    answer(refused(page, { formErrorDetail: "Refused.", fieldErrors: { toggleReason: "Say why." }, settingsRefused: true }));

    await headAction(user, t("rules.sets.disableGlobalTitle"));
    const toggle = await dialog(t("rules.sets.disableGlobalTitle"));
    await user.click(within(toggle).getByRole("button", { name: t("rules.sets.disableGlobalBtn") }));

    await waitFor(() => expect(within(toggle).getByText("Say why.")).toBeTruthy());
    expect(sent[0]!.form).toMatchObject({ allProjects: "false" });
  }),
);

test(
  "a shared set is created, and retired only after it is confirmed",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10626", async () => {
    const page = await sample("rule-sets");
    const spare = { setCode: "SPARE", name: "Spare", state: "ACTIVE", allProjects: false, latestRevNo: null, linkedProjectCount: 0 };
    const { user, sent } = await openPage(withProps(page, { sharedSets: [spare] }));

    await headAction(user, t("rules.sets.createTitle"));
    const create = await dialog(t("rules.sets.createTitle"));
    await user.type(within(create).getByRole("textbox", { name: t("rules.sets.code") }), "NEW_SET");
    await user.type(within(create).getByRole("textbox", { name: t("rules.sets.name") }), "New set");
    await user.click(within(create).getByRole("button", { name: t("rules.sets.createBtn") }));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.form).toEqual({ code: "NEW_SET", name: "New set" });
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    // a set is retired from its own page, where nothing else of the list stands beside it
    expect(within(rowOf("SPARE")).queryByRole("button", { name: t("ui.more") })).toBeNull();
    const detail = await sample("rule-set");
    const ruleSet = detail.props.ruleSet as { setCode: string };
    const opened = await openPage(
      withProps(detail, {
        ruleSet: { ...ruleSet, setCode: "SPARE", state: "ACTIVE", allProjects: false },
        linkedProjects: [],
        activeTab: "rules",
      }),
    );
    await headAction(opened.user, t("rules.sets.retire"));
    expect(opened.sent).toHaveLength(0);
    await opened.user.click(
      within(await screen.findByRole("alertdialog")).getByRole("button", { name: t("confirm.ruleSetRetire.submit") }),
    );
    await waitFor(() => expect(opened.sent).toHaveLength(1));
    expect(opened.sent[0]!.url).toContain("/rule-sets/SPARE/retire");
  }),
);

test(
  "a list of no shared sets says so",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10627", async () => {
    await openPage("rule-sets", { props: { sharedSets: [] } });

    expect(screen.getByText(t("rules.sets.empty"))).toBeTruthy();
  }),
);

test(
  "every part of the rules of a project opens on each device",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10628", async () => {
    const names = [
      "rules",
      "rules-publish",
      "rules-revisions",
      "rules-proposals",
      "rules-acks",
      "rules-violations",
      "rule-set",
      "rule-set-publish",
      "rule-sets",
    ];
    for (const device of ["desktop", "tablet", "phone"] satisfies Device[]) {
      for (const name of names) {
        await openPage(name, { device });
        expect(screen.getAllByRole("heading").length, `${name} on a ${device}`).toBeGreaterThan(0);
      }
    }
  }),
);

test(
  "a completion without the acknowledged rules names them and offers a reason to waive them",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10629", async () => {
    const page = await sample("task");
    const missing = [{ ruleId: "STUDIO-R-0001", verNo: 1, title: "Run the recovery tests" }];
    const { user } = await openPage(withProps(page, { ruleCheckWarning: { missing }, ruleCheckCompletion: "COMPLETED" }));

    await headAction(user, t("status.openSheet"));
    const change = await dialog(t("status.title"));
    await user.selectOptions(within(change).getByRole("combobox", { name: t("status.to") }), "COMPLETED");

    expect(within(change).getByText(t("status.rulesUncheckedNoteTitle", missing.length))).toBeTruthy();
    expect(change.textContent).toContain("STUDIO-R-0001 v1 Run the recovery tests");
    expect(
      within(change)
        .getByRole("textbox", { name: new RegExp(`^${t("status.rules.waiver")}`) })
        .getAttribute("name"),
    ).toBe("rulesWaivedReason");
  }),
);
