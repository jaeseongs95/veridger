// SPDX-License-Identifier: AGPL-3.0-or-later
// What the server sends to the OAuth page (OAuthScreens and OAuthPages).
import type { Paging, ProjectView, Refusal } from "@/lib/types";

export interface Client {
  clientId: string;
  clientName: string;
  redirectUris: string[];
  registrationKind: string;
  authMethod: string;
  createdAt: string;
  createdBy: string;
  revokedAt: string | null;
  revokedBy: string | null;
  isLive: boolean;
}

export interface Family {
  familyId: string;
  clientId: string;
  authorId: { value: string };
  resourceUri: string;
  grantedScopes: string;
  approvedBy: string;
  createdAt: string;
  refreshedAt: string;
  expiresAt: string;
  revokedAt: string | null;
  revokedBy: string | null;
  revocationReason: string | null;
}

export interface SigningKey {
  keyId: string;
  state: string;
  createdAt: string;
  retiredAt: string | null;
}

export interface KeyRequest {
  id: string;
  requestedBy: string;
  requestedAt: string;
  fulfilledAt: string | null;
  newKeyId: string | null;
  note: string | null;
}

export interface CiToken {
  id: string;
  projectId: string;
  milestoneId: string | null;
  label: string;
  tokenPrefix: string;
  createdBy: string;
  createdAt: string;
  expiresAt: string;
  lastUsedAt: string | null;
  isRevoked: boolean;
}

export interface TrustPolicy {
  id: string;
  projectId: string;
  label: string;
  issuer: string;
  audience: string;
  subjectPattern: string;
  state: string;
  version: number;
  allowsSync: boolean;
}

/** The lifetimes that apply now, chosen on the page or set for the server. */
/** The lifetimes that the console knows to apply, and the built-in ones that apply when the MCP server has none of its own. */
export interface LifetimesInForce {
  accessTokenTtl?: string;
  refreshTokenTtl?: string;
  builtIn: { accessTokenTtl: string; refreshTokenTtl: string };
}

export interface AuditEntry {
  id: number;
  at: string;
  actor: string;
  operation: string;
  subject: string;
  detail: string | null;
  /** The detail taken apart; what could not be has no name. */
  details: { name: string; value: string }[];
}

interface Setting {
  opState: string;
  dcrEnabled: boolean;
  dcrMaxClients: number;
  pruneRetention: string;
  dcrRedirectHosts: string[];
}

export interface OAuthProps extends Refusal {
  activeTab: string | null;
  tabHrefs: Record<string, string>;
  returnTo: string;
  now: string;
  sizes: number[];
  stepUpVerified: boolean;
  stepUpMethod: string | null;
  filter: {
    allClients: boolean;
    allConnections: boolean;
    clientId: string | null;
    authorId: string | null;
    projectId: string | null;
    refreshed: string | null;
    auditAction?: string[] | null;
    auditDays?: string | null;
    auditText?: string | null;
  };

  clients: Client[];
  clientShown: Record<string, string>;
  clientTotal: number;
  liveClientCount: number;
  liveFamiliesByClient: Record<string, number>;
  clientPaging: Paging;
  authMethods: string[];
  manualClientForm: { clientName: string; redirectUrisText: string; authMethod: string };
  createdOAuthClient?: { clientId: string; clientName: string; clientSecret: string | null } | null;

  families: Family[];
  familyTotal: number;
  liveFamilyCount: number;
  /** How many connections match the filters of the list; absent without a filter. */
  familyMatching?: number;
  clientNames: Record<string, string>;
  familyLive: Record<string, boolean>;
  connectionPaging: Paging;
  oauthProjects: ProjectView[];

  signingKeys: SigningKey[];
  pendingKeyRequests: KeyRequest[];
  recentKeyRequests: KeyRequest[];
  jwksPreviewJson: string;

  oauthEnabled: boolean;
  enabledSetting: string;
  resourceSetting: string;
  mcpResourceUrl: string;
  mcpCheckCommand: string;
  livePendingConsents: number;
  liveDynamicClients: number;
  oauthSetting: { opState: string; dcrEnabledFlag: number | null; dcrMaxClients: number | null; pruneRetentionSec: number | null; updatedAt: string | null };
  effectiveOAuthSetting: Setting;
  settingForm: { opState: string; dcrEnabled: string; dcrMaxClients: string; pruneRetention: string; dcrRedirectHostsText: string; shown: string };
  yamlCeiling: { enabled: boolean; dcrEnabled: boolean; dcrMaxClients: number };
  ceilingPruneRetentionText: string;
  tokenPolicy: { accessTokenTtl: string | null; refreshTokenTtl: string | null; updatedBy: string | null; updatedAt: string | null; overridden: boolean };
  resetTokenPolicyForm?: { shown: string } | null;
  tokenPolicyForm: { accessTokenTtl: string; refreshTokenTtl: string; shown: string };
  tokenPolicyAccessRange: string;
  tokenPolicyRefreshRange: string;
  lifetimesInForce?: LifetimesInForce;

  ciTokens: CiToken[];
  ciTrustPolicies: TrustPolicy[];
  ciTrustStateForm?: { policyId: string | null; version: string | null } | null;
  projectNames: Record<string, string>;
  milestoneNames: Record<string, string>;

  auditEntries: AuditEntry[];
  auditNextHref: string | null;
  auditActorMethods: Record<string, string>;
  /** The names of the clients that records of this page are about. */
  auditClientNames?: Record<string, string>;
  /** The actions of the audit tab, to narrow its records to one. */
  auditActions?: string[];
  /** The periods, in days back from now, that the audit records can be narrowed to. */
  auditDayChoices?: number[];
}
