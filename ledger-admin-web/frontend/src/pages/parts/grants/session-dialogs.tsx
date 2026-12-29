// SPDX-License-Identifier: AGPL-3.0-or-later
// Renaming a session, taking its permissions away and deleting it.
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Input } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Facts } from "@/ui/layout";
import { Notice } from "@/ui/status";
import { Code } from "@/ui/text";
import type { GrantsProps } from "./model";

export function AliasDialog({ author, label, alias, shownAlias, onClose }: { author: string; label: string; alias: string | null; shownAlias: string; onClose: () => void }) {
  const { returnTo } = useProps<GrantsProps>();
  const [shown] = useState(shownAlias);
  const form = usePageForm("/grants/alias", { alias: alias ?? "" }, { onSaved: onClose, hidden: { author, shownAlias: shown, returnTo } });
  return (
    <Dialog open onClose={onClose} title={t("grants.session.editAlias")} description={label}>
      <Form form={form} save={t("common.save")} extra={<Button onClick={onClose}>{t("common.cancel")}</Button>}>
        <Field label={t("grants.session.alias")} error={form.error("alias")}>
          {(control) => <Input {...control} {...form.bind("alias")} required maxLength={80} />}
        </Field>
      </Form>
    </Dialog>
  );
}

export interface Revocation {
  author: string;
  label: string;
  project?: { id: string; name: string };
  count: number;
}

export function RevokeDialog({ author, label, project, count, onClose }: Revocation & { onClose: () => void }) {
  const { returnTo } = useProps<GrantsProps>();
  const form = usePageForm("/grants/revoke", {}, { onSaved: onClose, hidden: { author, project: project?.id ?? "", returnTo } });
  return (
    <Dialog open onClose={onClose} title={project ? t("grants.confirm.revokeProjectTitle", label, project.name) : t("grants.confirm.revokeSessionTitle", label)}>
      <Form form={form} save={t(project ? "grants.project.revokeAll" : "grants.session.revokeAll")} look="danger" extra={<Button onClick={onClose}>{t("common.cancel")}</Button>}>
        <Notice tone="bad">{t(project ? "grants.confirm.revokeProjectImpact" : "grants.confirm.revokeSessionImpact")}</Notice>
        <Facts
          items={[
            [t("grants.author"), label],
            [t("common.project"), project?.name ?? t("common.allProjects")],
            [t("grants.detail.permissions"), t("grants.confirm.permissionCount", count)],
          ]}
        />
      </Form>
    </Dialog>
  );
}

export function DeleteDialog({ author, label, sessionNo, count, onClose }: { author: string; label: string; sessionNo: number; count: number; onClose: () => void }) {
  const { returnTo } = useProps<GrantsProps>();
  const form = usePageForm("/grants/session/delete", { confirmName: "" }, { onSaved: onClose, hidden: { author, sessionNo: String(sessionNo), returnTo } });
  return (
    <Dialog open onClose={onClose} title={t("grants.confirm.deleteTitle", label)}>
      <Form form={form} save={t("grants.session.delete")} look="danger" blocked={form.data.confirmName.trim() !== label} extra={<Button onClick={onClose}>{t("common.cancel")}</Button>}>
        <Notice tone="bad">{t("grants.session.deleteHelp")}</Notice>
        <Facts
          items={[
            [t("grants.author"), label],
            [t("grants.detail.permissions"), t("grants.confirm.permissionCount", count)],
          ]}
        />
        <Field
          label={t("grants.confirm.typeName")}
          hint={
            <>
              {t("grants.confirm.typeNameHint")} <Code>{label}</Code>
            </>
          }
        >
          {(control) => <Input {...control} {...form.bind("confirmName")} required />}
        </Field>
      </Form>
    </Dialog>
  );
}
