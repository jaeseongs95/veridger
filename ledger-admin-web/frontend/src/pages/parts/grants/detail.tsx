// SPDX-License-Identifier: AGPL-3.0-or-later
// One session: who it is, what it holds on each project and what takes that away.
import { Plus } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { SearchBox } from "@/records/controls";
import { NoMatch } from "@/records/list";
import { Button, ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { DialogFooter } from "@/ui/dialog-footer";
import { Empty, Facts } from "@/ui/layout";
import { Menu } from "@/ui/menu";
import { PageRows, PART_ROWS, TextToggle } from "@/ui/more";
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
      return {
        name: label("grantMatrixCol", prefix),
        count: members.filter((token) => grant.scopes.includes(token)).length,
        of: members.length,
      };
    });
    const holds = [
      grant.read && t("grants.col.read"),
      ...groups.filter((one) => one.count > 0).map((one) => (one.count === one.of ? one.name : `${one.name} ${one.count}/${one.of}`)),
      grant.verify && t("grants.col.verify"),
    ].filter(Boolean);
    return {
      name: props.projectNames[grant.project] ?? grant.project,
      preset: preset ? label("preset", preset.name) : t("grants.preset.custom", grant.scopeCount),
      /** The name of the provided preset that it equals, or null. */
      named: preset ? label("preset", preset.name) : null,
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
  const lacking = [
    !grant.read && t("grants.col.read"),
    ...groups.filter((one) => one.count === 0).map((one) => one.name),
    !grant.verify && t("grants.col.verify"),
  ].filter(Boolean);
  return (
    <Dialog open onClose={onClose} title={name} description={preset}>
      <div className="space-y-4">
        <Facts
          items={[
            grant.read && [t("grants.col.read"), t("grants.verify.yes")],
            ...groups
              .filter((one) => one.count > 0)
              .map((one): [string, ReactNode] => [
                one.name,
                one.count === one.of ? t("grants.matrix.all") : t("grants.matrix.some", one.count, one.of),
              ]),
            grant.verify && [
              t("grants.col.verify"),
              <Badge key="verify" tone="warn">
                {t("grants.verify.yes")}
              </Badge>,
            ],
            [t("grants.expiresAt"), <Expiry key="expiry" grant={grant} />],
          ]}
        />
        {/* what is not held is one line, not a row of "none" for each */}
        {lacking.length > 0 && (
          <p className="text-sm text-muted">
            {t("grants.matrix.noneText")}: {lacking.join(" · ")}
          </p>
        )}
        {grant.note && <Note key={grant.note} text={grant.note} />}
        {/* at the bottom as the buttons of the other popups, so that a long note never pushes it off the screen */}
        <DialogFooter>
          <Button aria-label={t("grants.project.editScopesFor", name)} onClick={onEdit}>
            {t("grants.project.editScopes")}
          </Button>
        </DialogFooter>
      </div>
    </Dialog>
  );
}

/** A note starts with a few lines. */
function Note({ text }: { text: string }) {
  const [open, setOpen] = useState(false);
  return (
    <div>
      <p className={open ? "wrap-anywhere text-muted" : "line-clamp-3 wrap-anywhere text-muted"}>{text}</p>
      {text.length > 120 && (
        <TextToggle open={open} onClick={() => setOpen(!open)}>
          {t(open ? "ui.showLess" : "ui.showAll")}
        </TextToggle>
      )}
    </div>
  );
}

/** The projects of a session; many of them are searched by name, and the list shows one page of them. */
function Projects({ grants, onTask, author }: { grants: ProjectGrant[]; onTask: (task: Task) => void; author: string }) {
  const { Records } = useKit();
  const summary = useGrant();
  const [search, setSearch] = useState("");
  const query = search.trim().toLowerCase();
  const found = grants.filter((grant) => `${summary(grant).name} ${grant.project}`.toLowerCase().includes(query));
  return (
    <>
      {grants.length > 8 && <SearchBox live label={t("ui.findByName")} value={search} onSearch={setSearch} />}
      <Records
        name="grant-projects"
        plain
        label={t("grants.detail.projects")}
        rows={found}
        rowKey={(grant) => grant.project}
        onOpen={(grant) => onTask({ kind: "view", author, grant })}
        columns={[
          {
            key: "project",
            header: t("common.project"),
            main: true,
            cell: (grant) => <span title={grant.project}>{summary(grant).name}</span>,
          },
          {
            key: "summary",
            wrap: true,
            header: t("grants.detail.permissions"),
            cell: (grant) => (
              // what may be done, not how many permissions that is
              <span className="block w-max max-w-56 whitespace-normal break-keep break-words">
                {summary(grant).named ?? summary(grant).holds}
              </span>
            ),
          },
          { key: "expiry", header: t("grants.expiresAt"), essential: true, cell: (grant) => <Expiry grant={grant} /> },
        ]}
        item={(grant) => ({
          title: <span className="line-clamp-1 break-all">{summary(grant).name}</span>,
          status: <span className="line-clamp-1">{summary(grant).named ?? summary(grant).holds}</span>,
          facts: [
            <span key="expiry">
              {t("grants.expiresAt")} <Expiry grant={grant} />
            </span>,
          ],
        })}
        actions={(grant) => [{ label: t("grants.project.editScopes"), onSelect: () => onTask({ kind: "edit", author, grant }) }]}
        empty={<NoMatch onReset={() => setSearch("")} />}
      />
    </>
  );
}

export function Detail({ detail, onTask, heading = true }: { detail: SessionDetail; onTask: (task: Task) => void; heading?: boolean }) {
  const { card, session } = detail;
  const add = () =>
    onTask({
      kind: "add",
      session: {
        author: session.author,
        alias: session.alias,
        shownAlias: detail.shownAlias,
        label: detail.label,
        available: card.availableProjects,
      },
    });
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
          <Button
            onClick={() =>
              onTask({ kind: "alias", author: session.author, label: detail.label, alias: session.alias, shownAlias: detail.shownAlias })
            }
          >
            {t("grants.session.editAlias")}
          </Button>
          {/* in the head: under a long list of projects they were screens away */}
          <Menu
            label={t("grants.danger.title")}
            actions={[
              card.totalGrantCount > 0 && {
                label: t("grants.session.revokeAllAction"),
                danger: true,
                onSelect: () => onTask({ kind: "revoke", author: session.author, label: detail.label, count: card.totalGrantCount }),
              },
              {
                label: t("grants.session.deleteAction"),
                danger: true,
                onSelect: () =>
                  onTask({
                    kind: "delete",
                    author: session.author,
                    label: detail.label,
                    sessionNo: session.number,
                    count: card.totalGrantCount,
                  }),
              },
            ]}
          />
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
          // a part of a page: its own pages are short
          <PageRows.Provider value={PART_ROWS}>
            <Projects key={session.author} grants={card.projects} author={session.author} onTask={onTask} />
          </PageRows.Provider>
        )}
      </div>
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
