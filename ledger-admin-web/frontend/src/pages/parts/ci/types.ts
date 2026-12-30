// SPDX-License-Identifier: AGPL-3.0-or-later

export interface CiToken {
  id: string;
  milestoneId: string | null;
  label: string;
  tokenPrefix: string;
  expiresAt: string;
  lastUsedAt: string | null;
  isRevoked: boolean;
}

export interface Policy {
  id: string;
  label: string;
  issuer: string;
  audience: string;
  subjectPattern: string;
  refClaim: string | null;
  commitClaim: string | null;
  state: string;
  version: number;
  allowsSync: boolean;
  allowsPrivateJwks: boolean;
}

export interface CiProps {
  now: string;
  projectId: string;
  projectName: string;
  activeMilestones: { id: string; name: string }[];
  milestoneNames: Record<string, string>;
  ciTokens: CiToken[];
  oidcPolicies: Policy[];
  policyRulesText: Record<string, string>;
  defaultAudience: string;
  tokenForm: { label: string; milestoneId: string; ttlDays: string };
  policyForm: {
    policyId: string | null;
    version: string | null;
    label: string | null;
    issuer: string | null;
    audience: string | null;
    subjectPattern: string | null;
    claimRulesText: string | null;
    allowSync: boolean;
    allowPrivateJwks: boolean;
    refClaim: string | null;
    commitClaim: string | null;
  };
  createdCiToken?: { id: string; label: string; prefix: string; rawToken: string } | null;
  refusedPolicyId?: string | null;
  refusedVersion?: string | null;
  stepUpVerified: boolean;
  stepUpMethod: string | null;
  returnTo: string;
  limits: { ciTokenLabel: number; oidcLabel: number; oidcClaimName: number };
}

export const ciPath = (projectId: string) => `/projects/${encodeURIComponent(projectId)}/ci`;
