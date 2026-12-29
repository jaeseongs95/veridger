// SPDX-License-Identifier: AGPL-3.0-or-later
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, localName, useNames } from "@/lib/labels";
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
  const format = (def: AttributeDef) => [label("attrFormat", def.type), def.codeGroup && label("codeGroup", def.codeGroup)].filter(Boolean).join(" · ");
  const rules = (def: AttributeDef) =>
    [def.multi && t("attrs.multi", def.maxCount), def.marksMainCode && t("attrs.main"), def.required && t("attrs.required")].filter(Boolean).join(" · ");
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
  const name = (def: AttributeDef) => (
    <>
      <span className="mr-2">{title(def)}</span>
      {def.system && <Badge>{t("attrs.system")}</Badge>}
    </>
  );
  const state = (def: AttributeDef) => <Status tone={def.state === "ACTIVE" ? "good" : "neutral"}>{label("codeState", def.state)}</Status>;
  return (
    <Records
      name="project-attributes"
      label={t("attrs.title")}
      rows={definitions}
      rowKey={(def) => def.name}
      columns={[
        { key: "label", header: t("attrs.label"), main: true, cell: name },
        { key: "name", header: t("attrs.name"), cell: (def) => <Code>{def.name}</Code> },
        // Korean breaks between any two letters, which lets a narrow table squeeze the column to one letter a line
        { key: "type", wrap: true, header: t("attrs.type"), cell: (def) => <span className="block min-w-32 break-keep">{format(def)}</span> },
        { key: "state", header: t("common.state"), cell: state },
        { key: "rules", header: t("attrs.rules"), desktopOnly: true, cell: (def) => rules(def) || <None /> },
        { key: "default", header: t("attrs.default"), desktopOnly: true, cell: (def) => fallback(def) || <None /> },
        { key: "showWhen", largeOnly: true, header: t("attrs.showWhen"), desktopOnly: true, cell: (def) => shownWhen(def) || <None /> },
        { key: "sort", largeOnly: true, header: t("attrs.sort"), desktopOnly: true, align: "end", cell: (def) => def.sortOrder },
      ]}
      item={(def) => ({
        title: name(def),
        subtitle: def.name,
        status: state(def),
        facts: [format(def), rules(def), fallback(def) && `${t("attrs.default")}: ${fallback(def)}`, shownWhen(def)],
      })}
      actions={(def) => [{ label: t("attrs.edit"), onSelect: () => edit(def) }]}
      empty={<Empty title={t("common.noRows")} />}
    />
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
      <Dialog open={open !== null} onClose={close} title={t(open?.definition ? "attrs.modal.editTitle" : "attrs.modal.addTitle")} description={t("attrs.modal.hint")} side>
        {open && <DefinitionForm key={open.definition?.name ?? ""} definition={open.definition} onSaved={close} />}
      </Dialog>
    </Page>
  );
}
