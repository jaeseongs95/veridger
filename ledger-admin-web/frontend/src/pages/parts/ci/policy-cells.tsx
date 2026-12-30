// SPDX-License-Identifier: AGPL-3.0-or-later
// How a trust policy is shown in a row, the same in the list of a project and in the list of all projects.
import { t } from "@/lib/i18n";
import { Badge } from "@/ui/status";
import { Code } from "@/ui/text";

/** How much of the end of a subject pattern stays in view. */
const TAIL = 20;

/** The pattern of a repository host, `repo:<repository>:<what of it>`; a branch is told by its name alone. */
const OF_REPOSITORY = /^repo:([^:]+):(.+)$/;

/**
 * A subject pattern of a repository shows the repository and the branch or environment on two lines, without the words that
 * every such pattern has. Another pattern is cut in its middle: patterns differ at their ends. The whole text is the title.
 */
export const Subject = ({ text }: { text: string }) => {
  const [, repository, part] = OF_REPOSITORY.exec(text) ?? [];
  if (repository && part) {
    return (
      <Code className="block max-w-56 leading-tight 2xl:max-w-80">
        <span className="block whitespace-normal wrap-anywhere">
          <span className="block">{repository}</span>
          <span className="block text-muted">{part.replace(/^ref:refs\/heads\//, "").replace(/^ref:refs\//, "")}</span>
        </span>
      </Code>
    );
  }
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
