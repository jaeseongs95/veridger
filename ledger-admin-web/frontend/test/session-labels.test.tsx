// SPDX-License-Identifier: AGPL-3.0-or-later
// What the screens call the clients, the permissions of a session and the operations of the audit list.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { afterEach, expect, test } from "vitest";
import { loadMessages, t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { hostName } from "@/pages/parts/grants/model";
import { openPage, openRow, sample } from "./page";

veridgerKind("UNIT");

afterEach(async () => {
  await loadMessages("en");
});

const PERMISSIONS = [
  "read", "issue_create", "issue_update", "spec_create", "spec_update", "task_create", "task_update", "deliverable_create",
  "deliverable_update", "milestone_create", "milestone_update", "adr_create", "adr_update", "verification_record", "verify",
  "test_sync", "test_upload", "test_scope", "rule_propose", "rule_publish",
];

/** The card of the first project of a session that holds these permissions. */
async function projectCard(scopes: string[]) {
  const page = await sample("grants-session");
  const detail = page.props.sessionDetail as { card: { projects: Record<string, unknown>[] } };
  detail.card.projects = [{ ...detail.card.projects[0], scopes, scopeCount: scopes.length, read: scopes.includes("read"), verify: scopes.includes("verify") }];
  page.props.scopes = PERMISSIONS;
  page.props.providedPresets = [{ name: "review", scopes: ["read", "issue_create", "verification_record", "verify"] }];
  const { user } = await openPage(page);
  return openRow(user, /스튜디오 편집기/);
}

test(
  "every permission shows in one place of the card of a project: a session that holds only it is not shown as holding nothing",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7312", async () => {
    for (const permission of PERMISSIONS) {
      const card = await projectCard([permission]);
      const values = [...card.querySelectorAll("dd")];
      // the last value of the card is the expiry
      const held = values.slice(0, -1).filter((value) => value.textContent !== t("grants.matrix.noneText"));
      expect(held.length, permission).toBe(1);
    }
  }),
);

test(
  "a project card names the provided preset when the session holds exactly its permissions, and none when one is added",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-7313", async () => {
    const review = ["verify", "read", "verification_record", "issue_create"];
    expect((await projectCard(review)).textContent).toContain(t("grants.preset.review"));
    const more = (await projectCard([...review, "test_sync"])).textContent;
    expect(more).not.toContain(t("grants.preset.review"));
    expect(more).toContain(t("grants.preset.custom", 5));
  }),
);

test(
  "clients, OAuth scopes, CI permissions, sign-in methods, audit subjects and the attributes of a project have their words in Korean and English, and an unknown value is shown as it is written",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-2856", async () => {
    const subjects = [
      ["oauth-setting", "OAuth 런타임 설정", "OAuth runtime settings"],
      ["oauth-token-policy", "OAuth 토큰 수명 정책", "OAuth token lifetime policy"],
      ["oauth-signing-key", "OAuth 서명 키", "OAuth signing key"],
      ["oauth-pending-consent", "대기 중인 OAuth 동의", "Pending OAuth consents"],
      ["all-oauth-grants", "전체 OAuth 연결", "All OAuth connections"],
      ["unused-dcr-clients", "미사용 DCR 클라이언트", "Unused DCR clients"],
    ] as const;

    await loadMessages("ko");
    expect(label("attrFormat", "CODE")).toBe("공통코드");
    for (const [host, name] of [["codex", "Codex"], [" Claude ", "Claude Code"], ["gemini", "Gemini"], ["antigravity", "Antigravity"], ["oauth", "OAuth"], ["Custom-Host", "Custom-Host"]] as const) {
      expect(hostName(host)).toBe(name);
    }
    expect(label("oauthScope", "mcp:tools")).toBe("MCP 도구 접근");
    expect(label("oauthScope", "offline_access")).toBe("오프라인 갱신");
    expect(label("oauthScope", "custom:scope")).toBe("custom:scope");
    expect(label("ciPermission", "test_upload")).toBe("테스트 결과 업로드");
    expect(label("ciPermission", "test_sync")).toBe("테스트 카탈로그 동기화");
    expect(label("signInMethod", "TOKEN")).toBe("소유자 토큰");
    expect(label("signInMethod", "PASSKEY")).toBe("패스키");
    expect(label("signInMethod", "CLI")).toBe("CLI");
    for (const [subject, korean] of subjects) expect(label("auditSubject", subject)).toBe(korean);
    expect(label("auditSubject", "raw-id")).toBe("raw-id");

    await loadMessages("en");
    expect(label("oauthScope", "mcp:tools")).toBe("MCP tools access");
    expect(label("ciPermission", "test_upload")).toBe("Test result upload");
    for (const [subject, , english] of subjects) expect(label("auditSubject", subject)).toBe(english);

    // the attributes of a project: a common code by its name, a flag as yes or no
    await openPage("projects", { app: { locale: "ko" } });
    expect(document.body.textContent).toContain("구분: 출판");
    expect(document.body.textContent).toContain("테스트 케이스 사용: 아니오");
    expect(document.body.textContent).toContain("테스트 케이스 사용: 예");
  }),
);
