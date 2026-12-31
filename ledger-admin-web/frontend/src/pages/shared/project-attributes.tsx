// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, localName, useNames } from "@/lib/labels";
import { useNarrowed } from "@/pages/parts/ci/narrow";
import { type AttributesProps, DefinitionForm } from "@/pages/parts/projects/definition";
import type { AttributeDef } from "@/pages/parts/projects/types";
import { Dialog } from "@/ui/dialog";
import { Empty } from "@/ui/layout";
import { Badge, Status } from "@/ui/status";
import { Code, None } from "@/ui/text";

function Definitions({ edit }: { edit: (definition: AttributeDef) => void }) {
  const { definitions } = useProps<AttributesProps>();
  const { Records } = useKit();
  const names = useNames();
  const title = (def: AttributeDef) => localName(def.nameKo, def.nameEn, def.name);
  const format = (def: AttributeDef) =>
    [label("attrFormat", def.type), def.codeGroup && label("codeGroup", def.codeGroup)].filter(Boolean).join(" · ");
  const rules = (def: AttributeDef) =>
    [def.multi && t("attrs.multi", def.maxCount), def.marksMainCode && t("attrs.main"), def.required && t("attrs.required")]
      .filter(Boolean)
      .join(" · ");
  const fallback = (def: AttributeDef) => {
    if (def.defaultValue === null) return "";
    if (def.type === "FLAG") return t(def.defaultValue === "Y" ? "common.yes" : "common.no");
    return def.codeGroup ? names.code(def.codeGroup, def.defaultValue) : def.defaultValue;
  };
  const shownWhen = (def: AttributeDef) => {
    if (!def.showWhen) return "";
    const flag = definitions.find((other) => other.name === def.showWhen);
    return `${flag ? title(flag) : def.showWhen} = ${t("common.yes")}`;
  };
  const system = (def: AttributeDef) => def.system && <Badge className="shrink-0">{t("attrs.system")}</Badge>;
  // in the table the badge stands beside the label, not after it in the run of text; where both have no room it goes below, so
  // that the words of the label stay whole
  const name = (def: AttributeDef) => (
    <span className="flex flex-wrap items-center gap-x-2 gap-y-1">
      <span className="min-w-0 whitespace-normal break-words">{title(def)}</span>
      {system(def)}
    </span>
  );
  const state = (def: AttributeDef) => <Status tone={def.state === "ACTIVE" ? "good" : "neutral"}>{label("codeState", def.state)}</Status>;
  const { rows, bar, none, box, more } = useNarrowed(definitions, {
    whole: true,
    text: (def) => `${title(def)} ${def.name}`,
    choice: {
      label: t("common.state"),
      of: (def) => def.state,
      options: [...new Set(definitions.map((def) => def.state))].map((one) => ({ value: one, label: label("codeState", one) })),
    },
  });
  return (
    <div className="space-y-3">
      {bar}
      <div ref={box} className="space-y-3">
        <Records
          name="project-attributes"
          paged
          label={t("attrs.title")}
          rows={rows}
          rowKey={(def) => def.name}
          columns={[
            { key: "label", header: t("attrs.label"), main: true, cell: name },
            // the internal name matters to whoever writes programs against it, not to a reader of the list
            { key: "name", header: t("attrs.name"), desktopOnly: true, largeOnly: true, cell: (def) => <Code>{def.name}</Code> },
            // Korean breaks between any two letters, which lets a narrow table squeeze the column to one letter a line
            {
              key: "type",
              wrap: true,
              essential: true,
              header: t("attrs.type"),
              cell: (def) => <span className="block min-w-25 break-keep">{format(def)}</span>,
            },
            { key: "state", header: t("common.state"), essential: true, cell: state },
            // the first to give way where the list has no room, so that the name and the kind of an attribute are never cut
            {
              key: "rules",
              header: t("attrs.rules"),
              wrap: true,
              wideOnly: true,
              cell: (def) => (rules(def) ? <span className="block min-w-25 break-keep">{rules(def)}</span> : <None />),
            },
            { key: "default", header: t("attrs.default"), wideOnly: true, cell: (def) => fallback(def) || <None /> },
            { key: "showWhen", largeOnly: true, header: t("attrs.showWhen"), desktopOnly: true, cell: (def) => shownWhen(def) || <None /> },
            { key: "sort", largeOnly: true, header: t("attrs.sort"), desktopOnly: true, align: "end", cell: (def) => def.sortOrder },
          ]}
          item={(def) => ({
            // a card has the room for the whole label, so nothing is shortened there
            title: (
              <span className="break-words">
                <span className="mr-2">{title(def)}</span>
                {system(def)}
              </span>
            ),
            status: state(def),
            facts: [<span key="about">{[format(def), rules(def)].filter(Boolean).join(" · ")}</span>],
          })}
          actions={(def) => [{ label: t("attrs.edit"), onSelect: () => edit(def) }]}
          empty={none ?? <Empty title={t("common.noRows")} />}
        />
        {more}
      </div>
    </div>
  );
}

export default function ProjectAttributesPage() {
  const { Page } = useKit();
  const [open, setOpen] = useState<{ definition: AttributeDef | null } | null>(null);
  const close = () => setOpen(null);
  return (
    <Page
      title={t("attrs.title")}
      description={t("attrs.intro")}
      back={{ href: "/projects", label: t("attrs.back") }}
      primary={{ label: t("attrs.modal.addTitle"), icon: <Plus />, onSelect: () => setOpen({ definition: null }) }}
    >
      <Definitions edit={(definition) => setOpen({ definition })} />
      {/* what cannot be changed is told only where something exists to change */}
      <Dialog
        open={open !== null}
        onClose={close}
        title={t(open?.definition ? "attrs.modal.editTitle" : "attrs.modal.addTitle")}
        description={open?.definition ? t(open.definition.system ? "attrs.modal.hint" : "attrs.modal.typeHint") : undefined}
        side
      >
        {open && <DefinitionForm key={open.definition?.name ?? ""} definition={open.definition} onSaved={close} />}
      </Dialog>
    </Page>
  );
}
