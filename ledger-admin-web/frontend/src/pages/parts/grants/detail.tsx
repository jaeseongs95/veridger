// SPDX-License-Identifier: AGPL-3.0-or-later
// One session: who it is, what it holds on each project and what takes that away.
import { Plus } from "lucide-react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { Button, ButtonLink } from "@/ui/button";
import { Disclosure, Empty, Facts } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { CopyText, Time } from "@/ui/text";
import { type GrantsProps, hostName, groupsOf, type ProjectGrant, sameScopes, type SessionDetail, sessionLabel } from "./model";
import type { Task } from "./tasks";

function ProjectCard({ grant, onEdit }: { grant: ProjectGrant; onEdit: () => void }) {
  const props = useProps<GrantsProps>();
  const all = props.scopes;
  const name = props.projectNames[grant.project] ?? grant.project;
  const preset = props.providedPresets.find((one) => sameScopes(one.scopes, grant.scopes));
  const held = (on: boolean) => (on ? t("grants.verify.yes") : <span className="text-muted">{t("grants.matrix.noneText")}</span>);
  const group = (prefix: string): [string, React.ReactNode] => {
    const members = all.filter((token) => token.startsWith(`${prefix}_`));
    const count = members.filter((token) => grant.scopes.includes(token)).length;
    return [
      label("grantMatrixCol", prefix),
      count === members.length ? t("grants.matrix.all") : count === 0 ? <span className="text-muted">{t("grants.matrix.noneText")}</span> : t("grants.matrix.some", count, members.length),
    ];
  };
  return (
    <li className="space-y-3 py-4">
      <div className="flex flex-wrap items-start gap-2">
        <div className="min-w-0 flex-1">
          <h4 className="font-semibold" title={grant.project}>
            {name}
          </h4>
          <p className="text-sm text-muted">{preset ? label("preset", preset.name) : t("grants.preset.custom", grant.scopeCount)}</p>
          {grant.note && <p className="text-sm text-muted">{grant.note}</p>}
        </div>
        <Button aria-label={t("grants.project.editScopesFor", name)} onClick={onEdit}>
          {t("grants.project.editScopes")}
        </Button>
      </div>
      <Facts
        className="text-sm"
        items={[
          [t("grants.col.read"), held(grant.read)],
          ...groupsOf(all).map(group),
          [t("grants.col.verify"), grant.verify ? <Badge tone="warn">{t("grants.verify.yes")}</Badge> : held(false)],
          [
            t("grants.expiresAt"),
            <span key="expiry" className="flex flex-wrap items-center gap-2">
              {grant.expiresAt ? <Time at={grant.expiresAt} full /> : t("grants.never")}
              {grant.mixedExpiry && <Badge>{t("grants.mixedExpiry")}</Badge>}
            </span>,
          ],
        ]}
      />
    </li>
  );
}

export function Detail({ detail, onTask, heading = true }: { detail: SessionDetail; onTask: (task: Task) => void; heading?: boolean }) {
  const { card, session } = detail;
  const add = () =>
    onTask({ kind: "add", session: { author: session.author, alias: session.alias, shownAlias: detail.shownAlias, label: detail.label, available: card.availableProjects } });
  return (
    <div className="space-y-6">
      <div className="space-y-3">
        {heading && (
          <h2 className="text-lg font-semibold break-words" title={session.author}>
            <span className="sr-only">{t("grants.detail.titlePrefix")} </span>
            {sessionLabel(detail.label, session.author)}
          </h2>
        )}
        <div className="flex flex-wrap items-center gap-2">
          {card.host && <Badge>{hostName(card.host)}</Badge>}
          <CopyText text={session.author} className="text-sm text-muted" />
          <Button onClick={() => onTask({ kind: "alias", author: session.author, label: detail.label, alias: session.alias, shownAlias: detail.shownAlias })}>{t("grants.session.editAlias")}</Button>
        </div>
        <Facts
          items={[
            [t("grants.col.lastUsed"), detail.lastUsedAt ? <Time at={detail.lastUsedAt} full /> : t("grants.lastUsed.never")],
            [t("grants.col.expiry"), detail.earliestExpiry ? <Time at={detail.earliestExpiry} full /> : t("grants.never")],
            [t("grants.detail.permissions"), t("grants.detail.permissionCount", card.projectCount, card.totalGrantCount)],
          ]}
        />
      </div>
      <div className="space-y-3">
        <div className="flex flex-wrap items-center gap-2">
          <h3 className="mr-auto text-md font-semibold">{t("grants.detail.projects")}</h3>
          {card.availableProjects.length > 0 && <Button icon={<Plus />} onClick={add}>
              {t("grants.addProject")}
            </Button>}
        </div>
        {card.projects.length === 0 ? (
          <p className="text-muted">{t("grants.session.noProjects")}</p>
        ) : (
          <ul className="divide-y border-y">
            {card.projects.map((grant) => (
              <ProjectCard key={grant.project} grant={grant} onEdit={() => onTask({ kind: "edit", author: session.author, grant })} />
            ))}
          </ul>
        )}
      </div>
      <Disclosure plain title={t("grants.danger.title")}>
        <div className="space-y-4">
          {card.totalGrantCount > 0 && (
            <div className="space-y-2">
              <p className="text-sm text-muted">{t("grants.danger.revokeAllHelp", card.projectCount, card.totalGrantCount)}</p>
              <Button look="danger" onClick={() => onTask({ kind: "revoke", author: session.author, label: detail.label, count: card.totalGrantCount })}>
                {t("grants.session.revokeAllAction")}
              </Button>
            </div>
          )}
          <div className="space-y-2">
            <p className="text-sm text-muted">{t("grants.session.deleteHelp")}</p>
            <Button look="danger" onClick={() => onTask({ kind: "delete", author: session.author, label: detail.label, sessionNo: session.number, count: card.totalGrantCount })}>
              {t("grants.session.deleteAction")}
            </Button>
          </div>
        </div>
      </Disclosure>
    </div>
  );
}

/** Why there is no detail for the session that the address names. */
export function MissingSession() {
  const { resetHref } = useProps<GrantsProps>();
  return (
    <Empty title={t("grants.detail.missingTitle")} action={<ButtonLink href={resetHref}>{t("common.resetFilters")}</ButtonLink>}>
      {t("grants.detail.missingHelp")}
    </Empty>
  );
}
