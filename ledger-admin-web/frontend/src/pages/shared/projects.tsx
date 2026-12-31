// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { SelectPill } from "@/devices/bar-filters";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { localName, useNames } from "@/lib/labels";
import { href } from "@/lib/links";
import { postOnce } from "@/lib/requests";
import { AddProjectForm, EditProjectForm } from "@/pages/parts/projects/forms";
import { QuickLinks } from "@/pages/parts/projects/links";
import type { Project, ProjectsProps } from "@/pages/parts/projects/types";
import { SearchBox } from "@/records/controls";
import { anyOption } from "@/records/filters";
import { Button } from "@/ui/button";
import { useConfirm } from "@/ui/confirm";
import { Dialog } from "@/ui/dialog";
import { Empty } from "@/ui/layout";
import type { Action } from "@/ui/menu";
import { LongText, useOwnRows } from "@/ui/more";
import { Badge, Status } from "@/ui/status";
import { Code, None } from "@/ui/text";

type Open = { kind: "add" } | { kind: "edit" | "links"; project: Project } | null;

function useAttributeText() {
  const { attributeHeaders } = useProps<ProjectsProps>();
  const names = useNames();
  // only what says something: a flag that is off and a choice of "none" are left out
  return (project: Project) =>
    attributeHeaders
      .flatMap((def) => {
        const stored = (project.attributes[def.name] ?? []).filter((value) => value !== "NONE" && !(def.type === "FLAG" && value === "N"));
        // the test attributes have their own badge
        if (stored.length === 0 || def.name === "test_cases") return [];
        const title = localName(def.nameKo, def.nameEn, def.name);
        if (def.type === "FLAG") return [title];
        const values = stored.map((value) => (def.type === "CODE" && def.codeGroup ? names.code(def.codeGroup, value) : value));
        return [`${title}: ${values.join(", ")}`];
      })
      .join(" · ");
}

function ProjectList({ open }: { open: (next: Open) => void }) {
  const { projects, defaultShown, verificationOff, refusedRow } = useProps<ProjectsProps>();
  const { Records } = useKit();
  const { ask, dialog } = useConfirm();
  const [search, setSearch] = useState("");
  const [usageShown, setUsageShown] = useState("active");
  const attributeText = useAttributeText();

  const query = search.trim().toLowerCase();
  const [sort, setSort] = useState("listed");
  const found = projects.filter(
    (project) =>
      (!usageShown || project.active === (usageShown === "active")) &&
      (!query || [project.id, project.displayName, project.code, project.title].join(" ").toLowerCase().includes(query)),
  );
  const rows =
    sort === "listed"
      ? found
      : found.toSorted((a, b) =>
          sort === "name"
            ? a.displayName.localeCompare(b.displayName, undefined, { numeric: true })
            : a.id.localeCompare(b.id, undefined, { numeric: true }),
        );

  // a refused row keeps the version it showed, so sending it again is refused until the page is loaded anew
  const fields = (project: Project) => ({
    id: project.id,
    version: String(refusedRow?.id === project.id ? refusedRow.version : project.version),
  });
  const post = (path: string, data: Record<string, string>) => postOnce(path, data, { preserveScroll: true });
  const verifies = (project: Project) => !verificationOff.includes(project.id);

  const actions = (project: Project): Action[] => {
    const required = verifies(project);
    const blocked = !project.active && !project.defaultProject;
    return [
      { label: t("projects.action.edit"), onSelect: () => open({ kind: "edit", project }) },
      { label: t("projects.quick.workRules"), href: `/projects/${encodeURIComponent(project.id)}/rules` },
      { label: t("projects.open"), onSelect: () => open({ kind: "links", project }) },
      {
        label: t(blocked ? "projects.default.inactiveHint" : project.defaultProject ? "projects.default.clear" : "projects.default.set"),
        disabled: blocked,
        onSelect: () => post("/projects/default", { ...fields(project), primary: String(!project.defaultProject), shown: defaultShown }),
      },
      {
        label: t(required ? "projects.verify.stop" : "projects.verify.require"),
        // it ends a check of every later completion: marked as what asks with a warning, like the deactivation below
        danger: required,
        onSelect: () => {
          const data = { ...fields(project), required: String(!required) };
          if (required)
            ask({
              title: t("projects.verify.stop"),
              body: t("projects.verify.stopBody"),
              submit: t("projects.verify.stop"),
              action: "/projects/verification",
              fields: data,
            });
          else post("/projects/verification", data);
        },
      },
      {
        label: t(project.active ? "projects.action.deactivate" : "projects.action.activate"),
        danger: project.active,
        onSelect: () => {
          const data = { ...fields(project), active: String(!project.active) };
          if (project.active) {
            const label = t("projects.action.deactivate");
            ask({
              title: label,
              body: t("projects.deactivate.confirm", project.displayName),
              submit: label,
              action: "/projects/active",
              fields: data,
            });
          } else post("/projects/active", data);
        },
      },
    ];
  };

  const name = (project: Project) => (
    <>
      <span className="mr-2">{project.displayName}</span>
      {project.defaultProject && <Badge tone="info">{t("projects.default.badge")}</Badge>}
    </>
  );
  const usage = (project: Project) => (
    <Status tone={project.active ? "good" : "neutral"}>{t(project.active ? "projects.active" : "projects.inactive")}</Status>
  );
  const tests = (project: Project) =>
    project.testsEnabled ? <Badge tone="good">{t(project.testGate ? "projects.tests.gate" : "projects.tests.on")}</Badge> : null;

  const { box, shown, more } = useOwnRows(rows);
  if (projects.length === 0)
    return (
      <Empty
        title={t("projects.none")}
        action={
          <Button look="primary" icon={<Plus />} onClick={() => open({ kind: "add" })}>
            {t("projects.add")}
          </Button>
        }
      />
    );
  return (
    <>
      <div className="flex flex-wrap items-center gap-2">
        <SearchBox live label={t("projects.search.label")} value={search} onSearch={setSearch} className="w-64 max-w-full" />
        <SelectPill
          filter={{
            type: "select",
            name: "shown",
            label: t("common.state"),
            value: usageShown,
            options: [anyOption(), ...["active", "inactive"].map((one) => ({ value: one, label: t(`projects.${one}`) }))],
            required: !(usageShown !== "active"),
          }}
          open={({ shown }) => setUsageShown(String(shown))}
        />
        <SelectPill
          filter={{
            type: "select",
            name: "sort",
            label: t("grants.sort.label"),
            required: true,
            value: sort,
            options: ["listed", "name", "id"].map((one) => ({ value: one, label: t(`projects.sort.${one}`) })),
          }}
          open={(changed) => setSort(String(changed.sort))}
        />
        {/* a list with pages has its count below it */}
        <output className={more ? "sr-only" : "text-sm text-muted"}>
          {t("common.rowCount", rows.length)}
        </output>
      </div>
      <div ref={box} className="space-y-3">
        <Records
          name="projects"
          paged
          label={t("projects.title")}
          rows={shown}
          rowKey={(project) => project.id}
          href={(project) => href("/", { project: project.id })}
          columns={[
            { key: "name", header: t("projects.name"), main: true, cell: name },
            { key: "id", header: t("col.id"), cell: (project) => <Code className="text-muted">{project.id}</Code> },
            { key: "status", header: t("projects.status"), cell: usage },
            {
              key: "verify",
              header: t("projects.verifyColumn"),
              cell: (project) => t(verifies(project) ? "projects.verifyOn" : "projects.attributes.no"),
            },
            {
              key: "attributes",
              header: t("projects.attributes"),
              cell: (project) => {
                const text = attributeText(project);
                return (
                  <span className="flex items-center gap-2">
                    {tests(project)}
                    {text && (
                      <LongText few key={text}>
                        <span className="block w-max max-w-72 2xl:max-w-96 in-data-whole:max-w-[30vw] whitespace-normal break-words">{text}</span>
                      </LongText>
                    )}
                    {!text && !project.testsEnabled && <None />}
                  </span>
                );
              },
            },
          ]}
          item={(project) => ({
            title: <span className="line-clamp-1 break-all">{name(project)}</span>,
            subtitle: project.id,
            status: usage(project),
            facts: [
              tests(project),
              attributeText(project) && (
                <span key="attributes" className="line-clamp-2">
                  {attributeText(project)}
                </span>
              ),
            ],
          })}
          actions={actions}
          empty={
            <Empty
              title={t("common.noMatch")}
              action={
                <Button
                  onClick={() => {
                    setSearch("");
                    setUsageShown("");
                  }}
                >
                  {t("common.resetFilters")}
                </Button>
              }
            />
          }
        />
        {more}
      </div>
      {dialog}
    </>
  );
}

export default function ProjectsPage() {
  const { Page } = useKit();
  const [open, setOpen] = useState<Open>(null);
  const close = () => setOpen(null);
  return (
    <Page
      title={t("nav.projects")}
      primary={{ label: t("projects.add"), icon: <Plus />, onSelect: () => setOpen({ kind: "add" }) }}
      actions={[{ label: t("attrs.title"), href: "/project-attributes" }]}
    >
      <ProjectList open={setOpen} />
      <Dialog open={open?.kind === "add"} onClose={close} title={t("projects.add")} description={t("projects.modal.help")} side>
        <AddProjectForm onSaved={close} />
      </Dialog>
      <Dialog open={open?.kind === "edit"} onClose={close} title={t("projects.edit")} side>
        {open?.kind === "edit" && <EditProjectForm key={open.project.id} project={open.project} onSaved={close} />}
      </Dialog>
      <QuickLinks project={open?.kind === "links" ? open.project : null} onClose={close} />
    </Page>
  );
}
