// SPDX-License-Identifier: AGPL-3.0-or-later
// The OAuth page: its clients and connections, the credentials that are shown once and the settings.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen, waitFor, within } from "@testing-library/react";
import { describe, expect, test } from "vitest";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import type { Device } from "@/lib/types";
import { choose, dialog, held, openPage, openPart, type PageData, sample, settled, severalFilter, takeAction } from "./page";

veridgerKind("INT");

const MANUAL = "원격 도우미";
const DYNAMIC = "데스크톱 채팅 앱";
const CREATED = { clientId: "oc_new", clientName: "Script client", clientSecret: "ocs_secret" };

type Opened = Awaited<ReturnType<typeof openPage>>;

const button = (scope: HTMLElement, name: string | RegExp) => within(scope).getByRole<HTMLButtonElement>("button", { name });

async function rowAction(user: Opened["user"], row: RegExp, action: string) {
  await user.click(within(screen.getByRole("row", { name: row })).getByRole("button", { name: "More actions" }));
  await user.click(await screen.findByRole("menuitem", { name: action }));
}

const refused = (page: PageData, extra: Record<string, unknown>): PageData => ({
  ...page,
  props: { ...page.props, formErrorDetail: "Some entries need a change.", ...extra },
});

test(
  "the credentials of a new client take the focus and close only once the secret is stored, then the focus is on the content of the page; a revocation needs the exact name",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7702", async () => {
    const { sent, user } = await openPage("oauth-clients", { props: { createdOAuthClient: CREATED } });
    const panel = screen.getByRole("alert");
    expect(document.activeElement?.contains(panel)).toBe(true);
    const close = button(panel, "Close");
    expect(close.disabled).toBe(true);
    await user.click(within(panel).getByRole("checkbox", { name: "I have stored the secret in a safe place" }));
    expect(close.disabled).toBe(false);
    await user.click(close);
    await waitFor(() => expect(screen.queryByText("ocs_secret")).toBeNull());
    expect(document.activeElement).toBe(screen.getByRole("main"));

    await rowAction(user, new RegExp(MANUAL), "Revoke…");
    const asked = await dialog(`Revoke the client ${MANUAL}?`);
    await waitFor(() => expect(document.activeElement).toBe(button(asked, "Cancel")));
    const submit = button(asked, "Revoke client");
    const name = within(asked).getByRole("textbox", { name: "Type the name of the client to confirm" });
    expect(submit.disabled).toBe(true);
    await user.type(name, MANUAL.slice(0, -1));
    expect(submit.disabled).toBe(true);
    await user.type(name, MANUAL.slice(-1));
    expect(submit.disabled).toBe(false);
    await user.click(submit);
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toBe("/oauth/clients/revoke");
    expect(sent[0]!.form).toMatchObject({ clientId: "oc_f2bdab331650344c6a0389b8", confirmName: MANUAL });
  }),
);

test(
  "the edit dialog that is reopened for another client after a refusal holds no error of the earlier one, and the focus returns to its button",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7703", async () => {
    const page = await sample("oauth-clients");
    const clients = page.props.clients as Record<string, unknown>[];
    const second = { ...clients[1], clientId: "oc_beta", clientName: "Beta", redirectUris: ["https://beta.example.test/cb"] };
    const both = { ...page, props: { ...page.props, clients: [clients[1], second] } };
    const { answer, user } = await openPage(both);
    answer(() => ({ status: 400, page: refused(both, { fieldErrors: { editRedirectUrisText: "Use https." } }) }));
    await rowAction(user, new RegExp(MANUAL), "Edit…");
    let form = await dialog("Edit client");
    await user.click(button(form, "Save changes"));
    await within(form).findByText("Use https.");
    await settled();
    expect(within(form).getByRole("textbox", { name: "Allowed redirect URIs" }).getAttribute("aria-invalid")).toBe("true");
    await user.click(button(form, "Cancel"));
    // what was refused is not saved, so the way back asks first
    await user.click(await screen.findByRole("button", { name: "Discard and close" }));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    const trigger = within(screen.getByRole("row", { name: /Beta/ })).getByRole("button", { name: "More actions" });
    await rowAction(user, /Beta/, "Edit…");
    form = await dialog("Edit client");
    const redirects = within(form).getByRole<HTMLTextAreaElement>("textbox", { name: "Allowed redirect URIs" });
    expect(within(form).queryByRole("alert")).toBeNull();
    expect(within(form).queryByText("Use https.")).toBeNull();
    expect(redirects.hasAttribute("aria-invalid")).toBe(false);
    expect(redirects.getAttribute("aria-describedby")).toMatch(/^\S+-hint$/);
    expect(redirects.value).toBe("https://beta.example.test/cb");
    expect(within(form).getByRole<HTMLInputElement>("textbox", { name: "Client name" }).value).toBe("Beta");
    expect(within(form).getByText("oc_beta")).toBeTruthy();
    await user.click(button(form, "Cancel"));
    await waitFor(() => expect(document.activeElement).toBe(trigger));
  }),
);

test(
  "the hint of the redirect URIs states https or the loopback addresses without a fragment, and names no custom scheme",
  veridgerCase("PG_LEDGER_MCP-TC-INT-7800", async () => {
    const hint = async (locale: "en" | "ko", open: string) => {
      const { user } = await openPage("oauth-clients", { app: { locale } });
      await user.click(screen.getByRole("button", { name: open }));
      const uris = within(await dialog()).getByRole("textbox", { name: locale === "en" ? "Allowed redirect URIs" : /URI/ });
      return document.getElementById(uris.getAttribute("aria-describedby")!)!.textContent!;
    };
    const english = await hint("en", "Register client");
    for (const part of ["https://", "http://127.0.0.1", "http://[::1]", "http://localhost", "fragment"]) expect(english).toContain(part);
    expect(english).not.toMatch(/custom|scheme/i);
    const korean = await hint("ko", "클라이언트 등록");
    for (const part of ["https://", "http://127.0.0.1", "http://[::1]", "http://localhost", "프래그먼트"]) expect(korean).toContain(part);
    expect(korean).not.toMatch(/커스텀|스킴/);
  }),
);

test(
  "a client is registered with its authentication method, and a refusal of it is described on the group",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10582", async () => {
    const page = await sample("oauth-clients");
    const { sent, answer, user } = await openPage(page);
    answer(() => ({ status: 400, page: refused(page, { fieldErrors: { authMethod: "Unknown method." } }) }));
    await user.click(screen.getByRole("button", { name: "Register client" }));
    const form = await dialog("Register client");
    await user.type(within(form).getByRole("textbox", { name: "Client name" }), "Forms");
    await user.type(within(form).getByRole("textbox", { name: "Allowed redirect URIs" }), "https://forms.example.test/cb");
    await user.click(within(form).getByRole("radio", { name: /^Confidential client \(client_secret_post\)/ }));
    await user.click(button(form, "Register client"));
    await within(form).findByText("Unknown method.");
    expect(sent[0]!.form).toMatchObject({
      clientName: "Forms",
      redirectUrisText: "https://forms.example.test/cb",
      authMethod: "client_secret_post",
    });
    const group = within(form).getByRole("group", { name: "How the app proves itself" });
    expect(group.getAttribute("aria-describedby")).toBeTruthy();
  }),
);

test(
  "the details of a client give its whole ID with a button that copies it, and only a manual client can be edited",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10583", async () => {
    const { user } = await openPage("oauth-clients");
    await rowAction(user, new RegExp(DYNAMIC), "Details");
    const details = await dialog(DYNAMIC);
    expect(within(details).getByText("oc_cc8728555e07d41b35a0aace")).toBeTruthy();
    expect(button(details, "Copy: oc_cc8728555e07d41b35a0aace")).toBeTruthy();
    await user.click(button(details, "Close"));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await user.click(within(screen.getByRole("row", { name: new RegExp(DYNAMIC) })).getByRole("button", { name: "More actions" }));
    await screen.findByRole("menuitem", { name: "Revoke…" });
    expect(screen.queryByRole("menuitem", { name: "Edit…" })).toBeNull();
  }),
);

test(
  "the removals of what nobody uses ask first, and need a new sign-in",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10584", async () => {
    for (const verified of [false, true]) {
      const { sent, user } = await openPage("oauth-clients", { props: { stepUpVerified: verified, stepUpMethod: "token" } });
      // the menu of the page, not the menu of a row
      await user.click(screen.getAllByRole("button", { name: "More actions" }).find((one) => !one.closest("table"))!);
      await user.click(await screen.findByRole("menuitem", { name: "Prune unused DCR" }));
      const asked = await screen.findByRole("alertdialog");
      if (!verified) {
        expect(within(asked).getByLabelText("Re-enter owner token")).toBeTruthy();
        expect(sent).toEqual([]);
        continue;
      }
      const confirm = within(asked).getAllByRole("button").at(-1)!;
      await user.click(confirm);
      await waitFor(() => expect(sent[0]?.url).toBe("/oauth/clients/prune-dcr"));
    }
  }),
);

test(
  "a connection is revoked after a question, its ID is shown whole in its details, and several are revoked at once",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10585", async () => {
    const page = await sample("oauth-connections");
    const families = page.props.families as { familyId: string; authorId: { value: string } }[];
    const { sent, user } = await openPage(page, { props: { stepUpVerified: true } });
    const table = () => screen.getByRole("table", { name: "Connections" });
    const first = () => within(table()).getAllByRole("row")[1]!;
    await user.click(within(first()).getByRole("button", { name: "More actions" }));
    await user.click(await screen.findByRole("menuitem", { name: "Details" }));
    const details = await dialog();
    expect(button(details, `Copy: ${families[0]!.familyId}`)).toBeTruthy();
    await user.click(button(details, "Close"));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());

    await user.click(within(first()).getByRole("button", { name: "More actions" }));
    await user.click(await screen.findByRole("menuitem", { name: "Revoke…" }));
    await user.click(button(await screen.findByRole("alertdialog"), "End connection"));
    await waitFor(() => expect(sent).toHaveLength(1));
    await settled();

    await user.click(screen.getByRole("checkbox", { name: `Select connection ${families[0]!.familyId}` }));
    await user.click(screen.getByRole("button", { name: "Revoke selected (1)" }));
    await user.click(button(await screen.findByRole("alertdialog"), "Revoke selected"));
    await waitFor(() => expect(sent).toHaveLength(2));

    // what ends every connection waits in the menu of the tools of the list
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull());
    await takeAction(user, screen.getByRole("button", { name: /^Revoke selected/ }).parentElement!, "Revoke all connections…");
    const all = await dialog("Revoke all OAuth connections?");
    await user.type(within(all).getByRole("textbox", { name: "Reason (required)" }), "lost laptop");
    await user.click(button(all, "Revoke all connections"));
    await waitFor(() => expect(sent).toHaveLength(3));
    expect(sent.map((one) => one.url)).toEqual(["/oauth/grants/revoke", "/oauth/grants/revoke-selected", "/oauth/grants/revoke-all"]);
    expect(sent[0]!.form.familyId).toBe(families[0]!.familyId);
    expect(sent[2]!.form.reason).toBe("lost laptop");
  }),
);

test(
  "a key is rotated with a note, and a key that only verifies is retired once its ID is typed",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10586", async () => {
    const { sent, user } = await openPage("oauth-keys");
    await user.click(screen.getByRole("button", { name: "Request key rotation" }));
    const rotate = await dialog("Request key rotation");
    await user.type(within(rotate).getByRole("textbox", { name: "Rotation note (optional)" }), "yearly");
    await user.click(button(rotate, "Request key rotation"));
    await waitFor(() => expect(sent).toHaveLength(1));
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    await rowAction(user, /ok_0002/, "Retire…");
    const retire = await dialog("Retire signing key?");
    expect(button(retire, "Retire key").disabled).toBe(true);
    await user.type(within(retire).getByRole("textbox", { name: "Type the key ID to confirm" }), "ok_0002");
    await user.click(button(retire, "Retire key"));
    await waitFor(() => expect(sent).toHaveLength(2));
    expect(sent.map((one) => one.url)).toEqual(["/oauth/keys/rotate", "/oauth/keys/retire"]);
    expect(sent[1]!.form).toMatchObject({ keyId: "ok_0002", confirmKeyId: "ok_0002" });
  }),
);

test(
  "the runtime settings and the token lifetimes send what the page showed, and a save that needs a sign-in asks for it",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10587", async () => {
    const page = await sample("oauth-settings");
    const { sent, answer, user } = await openPage(page, { props: { stepUpVerified: false, stepUpMethod: "token" } });
    const lifetimes = page.props.tokenPolicyForm as { shown: string };
    await openPart(user, "Token lifetimes");
    await user.click(screen.getByRole("button", { name: "Save lifetimes" }));
    await waitFor(() => expect(sent).toHaveLength(1));
    expect(sent[0]!.url).toBe("/oauth/token-policy");
    expect(sent[0]!.form.shown).toBe(lifetimes.shown);
    answer(() => ({
      status: 403,
      page: refused(page, { formErrorCode: "REAUTH_REQUIRED", stepUpMethod: "token", stepUpVerified: false }),
    }));
    await openPart(user, "Runtime settings");
    await user.click(screen.getByRole("button", { name: "Save runtime settings" }));
    const asked = await dialog("Save runtime settings");
    expect(within(asked).getByLabelText("Re-enter owner token")).toBeTruthy();
    expect(sent[1]!.form.shown).toBe((page.props.settingForm as { shown: string }).shown);
  }),
);

describe.each<Device>(["desktop", "tablet", "phone"])("on a %s", (device) => {
  test(
    "the page says whether OAuth is on, and how to switch it on when it is off",
    veridgerCase("PG_LEDGER_MCP-TC-INT-10588", async () => {
      await openPage("oauth-status", {
        device,
        props: {
          oauthEnabled: false,
          mcpCheckCommand: "curl -s http://127.0.0.1:8765/.well-known/oauth-authorization-server",
          enabledSetting: "ledger.admin.oauth.enabled",
        },
      });
      expect(screen.getByText("ledger.admin.oauth.enabled=false")).toBeTruthy();
      expect(screen.getByText("curl -s http://127.0.0.1:8765/.well-known/oauth-authorization-server")).toBeTruthy();
      expect(screen.getByText("How to switch OAuth on")).toBeTruthy();
    }),
  );

  test(
    "lists with nothing in them say so",
    veridgerCase("PG_LEDGER_MCP-TC-INT-10589", async () => {
      await openPage("oauth-clients", { device, props: { clients: [], clientTotal: 0, liveClientCount: 0 } });
      expect(screen.getByText("No OAuth clients have been registered yet.")).toBeTruthy();
      await openPage("oauth-connections", { device, props: { families: [], familyTotal: 0 } });
      expect(screen.getByText("No connection has been approved yet.")).toBeTruthy();
      await openPage("oauth-audit", { device });
      expect(screen.getByText("No OAuth or CI audit records yet.")).toBeTruthy();
      await openPage("oauth-keys", { device, props: { signingKeys: [] } });
      expect(screen.getByText("No OAuth signing keys have been recorded yet.")).toBeTruthy();
    }),
  );

  test(
    "the audit records are narrowed to one action and to the last days, on the audit tab",
    veridgerCase("PG_LEDGER_MCP-TC-INT-10646", async () => {
      const { user, sent } = await openPage("oauth-audit", {
        device,
        props: { auditActions: ["OAUTH_CLIENT_ADDED", "OAUTH_GRANT_REVOKED"], auditDayChoices: [7, 30, 90] },
      });
      const asked = (index: number) => new URL(sent[index]!.url, "http://localhost").searchParams;
      // a sheet gathers the choices and applies them together; a bar applies each one at once
      if (device === "phone") {
        await user.click(screen.getByRole("button", { name: "Filters" }));
        const sheet = await dialog("Filters");
        await choose(user, severalFilter("Operation", within(sheet)), label("ownerAction", "OAUTH_GRANT_REVOKED"));
        await user.selectOptions(within(sheet).getByRole("combobox", { name: "Period" }), "30");
        await user.click(within(sheet).getByRole("button", { name: "Apply" }));
        await waitFor(() => expect(sent).toHaveLength(1));
        expect([asked(0).get("tab"), asked(0).get("auditAction"), asked(0).get("auditDays")]).toEqual([
          "audit",
          "OAUTH_GRANT_REVOKED",
          "30",
        ]);
        return;
      }
      await choose(user, severalFilter("Operation"), label("ownerAction", "OAUTH_GRANT_REVOKED"));
      await waitFor(() => expect(sent).toHaveLength(1));
      expect([asked(0).get("tab"), asked(0).get("auditAction")]).toEqual(["audit", "OAUTH_GRANT_REVOKED"]);
      await user.selectOptions(screen.getByRole("combobox", { name: "Period" }), "30");
      await waitFor(() => expect(sent).toHaveLength(2));
      expect([asked(1).get("tab"), asked(1).get("auditDays")]).toEqual(["audit", "30"]);
    }),
  );

  test(
    "the CI credentials and the audit records open their details",
    veridgerCase("PG_LEDGER_MCP-TC-INT-10590", async () => {
      const audit = [
        {
          id: 1,
          at: "2026-12-01T00:00:00Z",
          actor: "token:owner",
          operation: "CI_TOKEN_ISSUE",
          subject: "STUDIO",
          detail: 'client_name="My App" shard_size=4',
          details: [
            { name: "client_name", value: "My App" },
            { name: "shard_size", value: "4" },
          ],
        },
      ];
      let opened = await openPage("oauth-audit", {
        device,
        props: { auditEntries: audit, auditActorMethods: { "1": "TOKEN" }, auditNextHref: "/oauth?tab=audit&auditAfter=1" },
      });
      expect(screen.getByRole("link", { name: "Next" }).getAttribute("href")).toBe("/oauth?tab=audit&auditAfter=1");
      await takeAction(opened.user, document.body, "Details");
      const told = (await dialog()).textContent;
      expect(told).toContain("Client: My App");
      expect(told, "a name without a word of its own is read as words").toContain("shard size: 4");
      const ci = await sample("oauth-ci");
      opened = await openPage(ci, { device });
      for (const token of ci.props.ciTokens as { label: string }[]) expect(screen.getAllByText(token.label).length).toBeGreaterThan(0);
      await openPart(opened.user, "OIDC trust policies");
      for (const policy of ci.props.ciTrustPolicies as { label: string }[])
        expect(screen.getAllByText(policy.label).length).toBeGreaterThan(0);
    }),
  );

  test(
    "the menu has the OAuth entry while OAuth is off",
    veridgerCase("PG_LEDGER_MCP-TC-INT-10591", async () => {
      const { user } = await openPage("oauth-status", { device, app: { oauthEnabled: false } });
      if (device !== "desktop") await user.click(screen.getByRole("button", { name: /^(Open navigation menu|Menu)$/ }));
      expect((await screen.findAllByRole("link", { name: "OAuth clients" })).length).toBeGreaterThan(0);
    }),
  );
});

test(
  "the link that takes the chosen app off keeps the other filters of the connections",
  veridgerCase("PG_LEDGER_MCP-TC-INT-10690", async () => {
    const page = await sample("oauth-connections");
    const filter = { ...(page.props.filter as object), clientId: "oc_chosen", authorId: "claude", projectId: "STUDIO" };
    await openPage(page, { props: { filter } });

    const link = screen.getByRole("link", { name: t("oauth.families.clearClient", "oc_chosen") });
    const query = new URL(link.getAttribute("href")!, location.origin).searchParams;
    expect(query.get("clientId")).toBeNull();
    expect(query.get("tab")).toBe("connections");
    expect(query.get("authorId")).toBe("claude");
    expect(query.get("projectId")).toBe("STUDIO");
  }),
);

test("the links of the audit trail keep its filters, those that are on their way too", veridgerCase("PG_LEDGER_MCP-TC-INT-NEWE08", async () => {
  const page = await sample("oauth-audit");
  const filter = { ...(page.props.filter as object), auditText: "bench" };
  const { user, sent, answer } = await openPage(
    { ...page, url: "/oauth?tab=audit&auditText=bench&auditAfter=9" },
    { props: { filter, auditNextHref: "/oauth?tab=audit&auditText=bench&auditAfter=1&limit=50" } },
  );
  const reply = held();
  answer(() => reply.reply);
  const link = (name: string) => new URL(screen.getByRole("link", { name }).getAttribute("href")!, "http://console.test").searchParams;

  const newest = link(t("oauth.audit.newest"));
  expect([newest.get("tab"), newest.get("auditText"), newest.get("auditAfter")]).toEqual(["audit", "bench", null]);

  await user.click(screen.getByRole("button", { name: t("ui.clearSearch") }));
  await waitFor(() => expect(sent).toHaveLength(1));
  await waitFor(() => expect(link(t("paging.next")).has("auditText")).toBe(false));
  expect(link(t("paging.next")).has("auditAfter")).toBe(false);
  expect(link(t("oauth.audit.newest")).has("auditText")).toBe(false);
}));
