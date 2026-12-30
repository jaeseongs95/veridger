// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label, localName } from "@/lib/labels";
import { Choice } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Facts } from "@/ui/layout";
import { codeKey, type CodesProps, type CommonCode, RELATION_KIND } from "./types";

/** Retires a code or makes it active again. The form carries the code as the page showed it, with the new state. */
export function StateChange({ code, onSaved }: { code: CommonCode; onSaved: () => void }) {
  const { codeVersions } = useProps<CodesProps>();
  const [version] = useState(() => String(codeVersions[codeKey(code)] ?? ""));
  const retiring = code.state === "ACTIVE";
  const form = usePageForm(
    "/codes/state",
    // part of the form, so that the dialog asks before it closes over a ticked box
    { confirmReactivation: false as boolean },
    {
      onSaved,
      send: ({ confirmReactivation }) => ({
        version,
        group: code.group,
        code: code.code,
        nameKo: code.nameKo,
        nameEn: code.nameEn ?? "",
        descriptionKo: code.descriptionKo ?? "",
        descriptionEn: code.descriptionEn ?? "",
        sortOrder: String(code.sortOrder),
        direction: code.group === RELATION_KIND ? code.direction : "",
        state: retiring ? "INACTIVE" : "ACTIVE",
        ...(confirmReactivation ? { confirmReactivation: "yes" } : {}),
      }),
    },
  );
  const error = form.error("stateConfirmReactivation");
  return (
    <Form form={form} save={t(retiring ? "codes.modal.deactivateSubmit" : "codes.modal.reactivateSubmit")} look={retiring ? "danger" : "primary"} blocked={!retiring && !form.data.confirmReactivation}>
      <Facts
        items={[
          [t("codes.group"), label("codeGroup", code.group)],
          [t("codes.code"), code.code],
          [t("codes.nameKo"), localName(code.nameKo, code.nameEn, code.code)],
        ]}
      />
      {!retiring && (
        <div>
          <Choice label={t("codes.confirmReactivation")} required {...form.check("confirmReactivation")} />
          {error && <p className="text-sm text-bad">{error}</p>}
        </div>
      )}
    </Form>
  );
}
