// SPDX-License-Identifier: AGPL-3.0-or-later
// How a trust policy is shown in a row, the same in the list of a project and in the list of all projects.
import { t } from "@/lib/i18n";
import { Badge } from "@/ui/status";
import { Code } from "@/ui/text";

/** How much of the end of a subject pattern stays in view. */
const TAIL = 20;

/** A subject pattern cut in its middle: the patterns of one repository differ at their ends (the branch or the environment). */
export const Subject = ({ text }: { text: string }) => {
  const cut = Math.max(0, text.length - TAIL);
  return (
    <Code className="flex max-w-56 2xl:max-w-80">
      <span title={text} className="flex min-w-0">
        <span className="truncate">{text.slice(0, cut)}</span>
        <span className="shrink-0 whitespace-pre">{text.slice(cut)}</span>
      </span>
    </Code>
  );
};

/** What a policy may do, in one word each; the whole words are in the details. */
export const PermissionBadges = ({ sync }: { sync: boolean }) => (
  <span className="inline-flex gap-1 whitespace-nowrap">
    <Badge>{t("ci.oidc.permShort.test_upload")}</Badge>
    {sync && <Badge>{t("ci.oidc.permShort.test_sync")}</Badge>}
  </span>
);
