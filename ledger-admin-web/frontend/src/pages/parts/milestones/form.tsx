// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { Limits } from "@/lib/types";
import { Dialog } from "@/ui/dialog";
import { Field, Input, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";

interface Props {
  title: string;
  action: string;
  hidden: Record<string, string | number>;
  name?: string;
  description?: string | null;
  onClose: () => void;
}

/** The name and description of a milestone, new or existing. Mount it when it opens. */
export function MilestoneForm({ title, action, hidden, name = "", description, onClose }: Props) {
  const { limits } = useProps<{ limits: Limits }>();
  // a refused form keeps the version it was opened with, so that a second try cannot overwrite what was saved meanwhile
  const [opened] = useState(hidden);
  const form = usePageForm(action, { name, description: description ?? "" }, { hidden: opened, onSaved: onClose });
  return (
    <Dialog open onClose={onClose} title={title}>
      <Form form={form} save={t("common.save")}>
        <Field label={t("milestones.name")} error={form.error("name")}>
          {(control) => <Input {...control} {...form.bind("name")} required maxLength={limits.milestoneName} />}
        </Field>
        <Field label={t("milestones.description")} error={form.error("description")} optional>
          {(control) => <Textarea {...control} {...form.bind("description")} maxLength={1000} rows={5} />}
        </Field>
      </Form>
    </Dialog>
  );
}
