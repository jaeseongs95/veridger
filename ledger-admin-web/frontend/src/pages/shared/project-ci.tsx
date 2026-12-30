// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { CreatedToken } from "@/pages/parts/ci/created";
import { Policies } from "@/pages/parts/ci/policies";
import { PolicyForm } from "@/pages/parts/ci/policy-form";
import { TokenForm, Tokens } from "@/pages/parts/ci/tokens";
import type { CiProps } from "@/pages/parts/ci/types";
import { StepUp } from "@/records/reauth";
import { Dialog } from "@/ui/dialog";
import { Parts } from "@/ui/parts";

export default function ProjectCiPage() {
  const { Page } = useKit();
  const { projectId, projectName, stepUpVerified, ciTokens, oidcPolicies } = useProps<CiProps>();
  const [open, setOpen] = useState<"token" | "policy" | null>(null);
  const close = () => setOpen(null);
  return (
    <Page
      title={t("ci.page.title", projectName)}
      subtitle={projectId}
      back={{ href: "/projects", label: t("nav.projects") }}
      // without an icon: a phone keeps it in the menu under its words, not as a sign that no one can read
      actions={[{ label: t("ci.page.allProjects"), href: "/oauth?tab=ci" }]}
    >
      <CreatedToken />
      <Parts
        parts={[
          { key: "tokens", title: t("ci.tokens.title"), count: ciTokens.length, content: <Tokens add={() => setOpen("token")} /> },
          { key: "policies", title: t("ci.oidc.title"), count: oidcPolicies.length, content: <Policies add={() => setOpen("policy")} /> },
        ]}
      />
      <Dialog open={open === "token"} onClose={close} title={t("ci.tokens.issue")}>
        <TokenForm onSaved={close} />
      </Dialog>
      <Dialog open={open === "policy"} onClose={close} title={t("ci.oidc.add")} description={t("ci.oidc.intro")} side>
        <div className="space-y-5">
          {!stepUpVerified && <p className="text-sm text-muted">{t("ci.reauth.intro")}</p>}
          <StepUp>
            <PolicyForm onSaved={close} />
          </StepUp>
        </div>
      </Dialog>
    </Page>
  );
}
