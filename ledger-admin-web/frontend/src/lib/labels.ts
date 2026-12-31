// SPDX-License-Identifier: AGPL-3.0-or-later
import { useMemo } from "react";
import { useApp } from "./app";
import { hasText, locale, t } from "./i18n";
import type { AppInfo } from "./types";

/** Where the texts of each closed set of values stand in the message bundle. */
const PREFIX = {
  issueStatus: "issue.status",
  specStatus: "spec.status",
  taskState: "task.state",
  adrStatus: "adr.status",
  adrPart: "adr",
  entity: "entity",
  historyOp: "history.op",
  codeGroup: "codes.group",
  codeState: "codes.state",
  codeDirection: "codes.direction",
  checkResult: "deliverable.checkResult",
  criterionState: "criterion.state",
  deliverableAttachment: "deliverables.attachment",
  relationEnd: "issue.relationEnd",
  scope: "grants.scope",
  scopeDesc: "grants.scope.desc",
  scopeHelp: "grants.scope.help",
  preset: "grants.preset",
  presetDesc: "grants.preset.desc",
  grantGroup: "grants.group",
  grantMatrixCol: "grants.matrix.col",
  grantStatus: "grants.status",
  grantSort: "grants.sort",
  testCaseState: "tests.caseState",
  testTagState: "tests.tagState",
  testCasePriority: "tests.priority",
  testPlanState: "tests.planState",
  testRunState: "tests.runState",
  testRunSource: "tests.runSource",
  testOutcome: "tests.outcome",
  testStanding: "tests.standing",
  coverageStanding: "coverage.standing",
  coverageListing: "coverage.list",
  itemStanding: "testsCard.items.standing",
  purposeStanding: "purposes.standing",
  purposeState: "purposes.state",
  attrFormat: "attrs.type",
  oauthScope: "oauth.scopeName",
  oauthScopeDesc: "oauth.scope",
  oauthAuthMethod: "oauth.authMethod",
  oauthAuthMethodHelp: "oauth.authMethod.help",
  oauthRegKind: "oauth.regKind",
  oauthReason: "oauth.reason",
  oauthKeyState: "oauth.keyState",
  ciPermission: "ci.oidc.perm",
  ciOidcState: "ci.oidc.state",
  signInMethod: "sessions.method",
  ownerAction: "owner.action",
  auditSubject: "oauth.audit.subject",
  attention: "attention",
  mcpState: "mcp.state",
  mcpReason: "mcp.reason",
  milestoneStatus: "milestones.status",
  milestoneReadiness: "milestones.readiness",
  milestoneGroup: "milestones.confirm.group",
  ruleAction: "rules.action",
  ruleEnforce: "rules.enforce",
  ruleLevel: "rules.level",
  rulePhase: "rules.phase",
  ruleProposalState: "rules.proposal.state",
  ruleRole: "rules.role",
  ruleSetState: "rules.setState",
  statusVerification: "status.verification",
  selectorKind: "testsCard.selector.kind",
  selectorMode: "testsCard.selector.mode",
  updateAvailability: "updates.availability",
  updateQueue: "updates.queue",
  verificationOutcome: "verification.outcome",
  verificationResult: "verification.result",
} as const;

export type LabelKind = keyof typeof PREFIX;

/** The name of a value of a closed set; a value that has no text is shown as it is. */
export function label(kind: LabelKind, value: string | null | undefined): string {
  if (!value) return "";
  const token = value.trim().replace(/[:-]/g, "_");
  const key = [token, token.toUpperCase(), token.toLowerCase()].map((end) => `${PREFIX[kind]}.${end}`).find(hasText);
  return key ? t(key) : value;
}

/** The state of a record of any kind, as the history and the state card show it. */
export function stateLabel(entity: string, state: string | null | undefined): string {
  const kinds: Record<string, LabelKind> = {
    issue: "issueStatus",
    spec: "specStatus",
    task: "taskState",
    adr: "adrStatus",
    milestone: "milestoneStatus",
    test_case: "testCaseState",
    test_tag: "testTagState",
    test_plan: "testPlanState",
    test_run: "testRunState",
    purpose: "purposeState",
    criterion: "criterionState",
    rule_proposal: "ruleProposalState",
  };
  const kind = kinds[entity.toLowerCase()];
  return kind ? label(kind, state) : (state ?? "");
}

export function localName(nameKo: string | null, nameEn: string | null, fallback = ""): string {
  return (locale() === "ko" ? nameKo || nameEn : nameEn || nameKo) || fallback;
}

/** The owner and how the owner signed in, for the records that name the owner instead of a session. */
const OWNER = /^((token|passkey|oidc|shell):|(user:owner|console:owner|code:enroll)$)/;

/** A number that was generated and tells a reader nothing: hex digits and dashes, also after a short prefix such as "ct_". */
const GENERATED_ID = /^([a-z]+_)?[0-9a-f-]{16,}$/i;

/** The start of a generated number, which tells numbers apart without the whole that nobody reads; a typed name stays whole. */
export const shortId = (id: string) => (GENERATED_ID.test(id) ? id.slice(0, 8) : id);

/** The names of the kinds of authors that are not written as a word with a capital first letter. */
const TOOL_NAMES: Record<string, string> = { oauth: "OAuth", ci: "CI" };

/**
 * A session without a name, by its tool and its id: "claude:9c2e91e0-6a7c-…" is "Claude session 9c2e91e0", "claude:release-check"
 * is "Claude session release-check".
 */
export function unnamedSession(author: string): string {
  const colon = author.indexOf(":");
  if (colon < 1) return author;
  const tool = author.slice(0, colon);
  return t("ui.sessionUnnamed", TOOL_NAMES[tool] ?? tool.charAt(0).toUpperCase() + tool.slice(1), shortId(author.slice(colon + 1)));
}

/** The names that the owner keeps in the database: codes, projects and sessions. */
export function namesOf(app: AppInfo) {
  const codes = new Map(app.codes.map((code) => [`${code.group}\n${code.code}`, localName(code.nameKo, code.nameEn, code.code)]));
  const latest = (author: string, before: (session: AppInfo["sessions"][number]) => boolean) =>
    app.sessions
      .filter((session) => session.author === author && before(session))
      .sort((a, b) => a.number - b.number)
      .at(-1)?.alias ?? unnamedSession(author);
  return {
    code: (group: string, code: string | null | undefined) => (code ? (codes.get(`${group}\n${code}`) ?? code) : ""),
    project: (id: string | null | undefined) => (id ? (app.projects[id] ?? id) : ""),
    /** The name of a session, the one it had at that time or at that row of the history. */
    session(author: string | null | undefined, at?: string | number | null): string {
      if (!author) return "";
      if (OWNER.test(author)) return t("ui.owner");
      // a client that registers itself signs nobody in, and a server command is run by an operating system account
      if (author === "dcr:anonymous") return t("ui.anonymousRegistration");
      if (author.startsWith("cli:")) return t("oauth.audit.cliActor", author.slice(4));
      if (typeof at === "number") return latest(author, (session) => at > session.historyAfterId);
      return latest(author, (session) => !at || !session.openedAt || Date.parse(session.openedAt) <= Date.parse(at));
    },
  };
}

export function useNames() {
  const app = useApp();
  return useMemo(() => namesOf(app), [app]);
}
