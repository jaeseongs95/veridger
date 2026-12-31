// SPDX-License-Identifier: AGPL-3.0-or-later
// What the screens call the clients, the permissions of a session and the operations of the audit list.
import { veridgerCase, veridgerKind } from "@jaeseongs95/veridger-test-adapter/veridger-sdk.js";
import { screen } from "@testing-library/react";
import { afterEach, expect, test } from "vitest";
import { loadMessages, t } from "@/lib/i18n";
import { label, namesOf } from "@/lib/labels";
import type { AppInfo } from "@/lib/types";
import { hostName, sessionLabel } from "@/pages/parts/grants/model";
import { authorFilter } from "@/pages/parts/records/authors";
import { openPage, openRow, sample, withProps } from "./page";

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
  detail.card.projects = [
    { ...detail.card.projects[0], scopes, scopeCount: scopes.length, read: scopes.includes("read"), verify: scopes.includes("verify") },
  ];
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
      ["oauth-setting", "OAuth 동작 설정", "OAuth runtime settings"],
      ["oauth-token-policy", "OAuth 토큰 수명 정책", "OAuth token lifetime policy"],
      ["oauth-signing-key", "OAuth 서명 키", "OAuth signing key"],
      ["oauth-pending-consent", "대기 중인 OAuth 동의", "Pending OAuth consents"],
      ["all-oauth-grants", "전체 OAuth 연결", "All OAuth connections"],
      ["unused-dcr-clients", "미사용 DCR 클라이언트", "Unused DCR clients"],
    ] as const;

    await loadMessages("ko");
    expect(label("attrFormat", "CODE")).toBe("공통코드");
    for (const [host, name] of [
      ["codex", "Codex"],
      [" Claude ", "Claude Code"],
      ["gemini", "Gemini"],
      ["antigravity", "Antigravity"],
      ["oauth", "OAuth"],
      ["Custom-Host", "Custom-Host"],
    ] as const) {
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

    // the attributes of a project: a common code by its name, a flag that is on by its name alone, one that is off not at all;
    // the use of test cases has a badge of its own
    const projects = await sample("projects");
    const flag = { name: "review_needed", nameKo: "검토 필요", nameEn: "Needs review", type: "FLAG", codeGroup: null };
    const listed = (projects.props.projects as { id: string; attributes: Record<string, string[]> }[]).map((one) => ({
      ...one,
      attributes: { ...one.attributes, review_needed: [one.id === "STUDIO" ? "Y" : "N"] },
    }));
    await openPage(withProps(projects, { attributeHeaders: [...(projects.props.attributeHeaders as object[]), flag], projects: listed }), {
      app: { locale: "ko" },
    });
    const text = screen.getByRole("main").textContent!;
    expect(text).toContain("구분: 출판");
    const rowOf = (id: string) => screen.getAllByRole("row").find((one) => one.textContent!.includes(id))!.textContent;
    expect(rowOf("STUDIO"), "a flag that is on").toContain("검토 필요");
    expect(rowOf("PAYMENTS"), "a flag that is off").not.toContain("검토 필요");
    expect(text).not.toContain("검토 필요: ");
    expect(text).not.toContain("테스트 케이스 사용");
    expect(text).not.toContain("규칙 집행: ");
  }),
);

test(
  "an author without a name is shown by its words whole and by the start of a generated id, and one that is no session is not called one",
  veridgerCase("PG_LEDGER_MCP-TC-UNIT-8749", async () => {
    const names = namesOf({ codes: [], projects: {}, sessions: [] } as unknown as AppInfo);
    const uuid = "claude:9c2e91e0-6a7c-4f0e-9d2b-1f2a3b4c5d6e";

    expect(names.session("claude:admin-test-author")).toBe("Claude session admin-test-author");
    expect(names.session(uuid)).toBe("Claude session 9c2e91e0");
    expect(names.session("ci:ct_2d961e44c907cccc")).toBe("CI session ct_2d961");
    expect(sessionLabel(uuid, uuid)).toBe("Claude Code 9c2e91e0");
    expect(sessionLabel("claude:admin-test-author", "claude:admin-test-author")).toBe("claude:admin-test-author");

    // two sessions of one name are told apart by words that differ only after their eighth letter
    const filter = authorFilter("authorId", "Author", null, ["claude:admin-test-author", "claude:admin-test-reviewer"], () => "Reviewer");
    expect(filter.type === "select" && filter.options.slice(1).map((one) => one.label)).toEqual([
      "Reviewer (admin-test-author)",
      "Reviewer (admin-test-reviewer)",
    ]);

    // who signs nobody in, who runs a command on the server and who owns the ledger are no sessions
    for (const [language, anonymous, command, owner] of [
      ["en", "Anonymous registration", "Server command (ledger)", "Owner"],
      ["ko", "익명 등록", "서버 명령(ledger)", "소유자"],
    ] as const) {
      await loadMessages(language);
      expect(names.session("dcr:anonymous")).toBe(anonymous);
      expect(names.session("cli:ledger")).toBe(command);
      expect(names.session("user:owner")).toBe(owner);
      expect(names.session("code:enroll")).toBe(owner);
    }
  }),
);
