// SPDX-License-Identifier: AGPL-3.0-or-later
// One session: who it is, what it holds on each project and what takes that away.
import { Plus } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { SearchBox } from "@/records/controls";
import { Button, ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Disclosure, Empty, Facts } from "@/ui/layout";
import { LongText, useFew } from "@/ui/more";
import { Badge } from "@/ui/status";
import { CopyText, Time } from "@/ui/text";
import { type GrantsProps, hostName, groupsOf, type ProjectGrant, sameScopes, type SessionDetail, sessionLabel } from "./model";
import type { Task } from "./tasks";

/** What a session holds on one project, in a few words: what it lacks is told in the popup. */
function useGrant() {
  const props = useProps<GrantsProps>();
  const all = props.scopes;
  return (grant: ProjectGrant) => {
    const preset = props.providedPresets.find((one) => sameScopes(one.scopes, grant.scopes));
    const groups = groupsOf(all).map((prefix) => {
      const members = all.filter((token) => token.startsWith(`${prefix}_`));
      return { name: label("grantMatrixCol", prefix), count: members.filter((token) => grant.scopes.includes(token)).length, of: members.length };
    });
    const holds = [
      grant.read && t("grants.col.read"),
      ...groups.filter((one) => one.count > 0).map((one) => (one.count === one.of ? one.name : `${one.name} ${one.count}/${one.of}`)),
      grant.verify && t("grants.col.verify"),
    ].filter(Boolean);
    return {
      name: props.projectNames[grant.project] ?? grant.project,
      preset: preset ? label("preset", preset.name) : t("grants.preset.custom", grant.scopeCount),
      groups,
      holds: holds.join(" · "),
    };
  };
}

const Expiry = ({ grant }: { grant: ProjectGrant }) => (
  <span className="inline-flex flex-wrap items-center gap-2">
    {grant.expiresAt ? <Time at={grant.expiresAt} full /> : t("grants.never")}
    {grant.mixedExpiry && <Badge>{t("grants.mixedExpiry")}</Badge>}
  </span>
);

/** The permissions of one project in full, with its note. */
export function GrantView({ grant, onEdit, onClose }: { grant: ProjectGrant; onEdit: () => void; onClose: () => void }) {
  const { name, preset, groups } = useGrant()(grant);
  const held = (on: boolean) => (on ? t("grants.verify.yes") : <span className="text-muted">{t("grants.matrix.noneText")}</span>);
  return (
    <Dialog open onClose={onClose} title={name} description={preset}>
      <div className="space-y-4">
        <Facts
          items={[
            [t("grants.col.read"), held(grant.read)],
            ...groups.map((one): [string, ReactNode] => [
              one.name,
              one.count === one.of ? t("grants.matrix.all") : one.count === 0 ? <span className="text-muted">{t("grants.matrix.noneText")}</span> : t("grants.matrix.some", one.count, one.of),
            ]),
            [t("grants.col.verify"), grant.verify ? <Badge tone="warn">{t("grants.verify.yes")}</Badge> : held(false)],
            [t("grants.expiresAt"), <Expiry key="expiry" grant={grant} />],
          ]}
        />
        {grant.note && (
          <LongText key={grant.note}>
            <p className="wrap-anywhere text-muted">{grant.note}</p>
          </LongText>
        )}
        <Button aria-label={t("grants.project.editScopesFor", name)} onClick={onEdit}>
          {t("grants.project.editScopes")}
        </Button>
      </div>
    </Dialog>
  );
}

/** The projects of a session; many of them are searched by name and start with the first ones. */
function Projects({ grants, onTask, author }: { grants: ProjectGrant[]; onTask: (task: Task) => void; author: string }) {
  const { Records } = useKit();
  const summary = useGrant();
  const [search, setSearch] = useState("");
  const query = search.trim().toLowerCase();
  const found = grants.filter((grant) => `${summary(grant).name} ${grant.project}`.toLowerCase().includes(query));
  const { shown, more } = useFew(found, 10, 50);
  return (
    <>
      {grants.length > 8 && <SearchBox live label={t("ui.findByName")} value={search} onSearch={setSearch} />}
      <Records
        name="grant-projects"
        paged
        label={t("grants.detail.projects")}
        rows={shown}
        rowKey={(grant) => grant.project}
        onOpen={(grant) => onTask({ kind: "view", author, grant })}
        columns={[
          { key: "project", header: t("common.project"), main: true, cell: (grant) => <span title={grant.project}>{summary(grant).name}</span> },
          {
            key: "summary",
            wrap: true,
            header: t("grants.detail.permissions"),
            cell: (grant) => (
              <span className="block max-w-56 truncate break-keep" title={summary(grant).holds}>
                {summary(grant).preset}
              </span>
            ),
          },
          { key: "expiry", header: t("grants.expiresAt"), cell: (grant) => <Expiry grant={grant} /> },
        ]}
        item={(grant) => ({
          title: summary(grant).name,
          subtitle: summary(grant).preset,
          facts: [summary(grant).holds, <Expiry key="expiry" grant={grant} />],
        })}
        actions={(grant) => [{ label: t("grants.project.editScopes"), onSelect: () => onTask({ kind: "edit", author, grant }) }]}
        empty={<p className="text-muted">{t("ui.nothingFound")}</p>}
      />
      {more}
    </>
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
          <Projects key={session.author} grants={card.projects} author={session.author} onTask={onTask} />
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
