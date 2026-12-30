// SPDX-License-Identifier: AGPL-3.0-or-later
// A record without another state has no dialog of the change, so the page says what the dialog would have said.
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { Refusal } from "@/lib/types";
import type { ItemPage } from "@/records/item/types";
import { Notice } from "@/ui/status";

type Props = ItemPage & Refusal & { statusFormFailed?: boolean | null };

/** The refusal of a change that was sent before the record lost its other states. It belongs to the content, which is never folded. */
export function StatusRefusal() {
  const { statusChoices, statusFormFailed, formErrorDetail } = useProps<Props>();
  if (statusChoices.targets.length > 0 || !statusFormFailed || !formErrorDetail) return null;
  return (
    <Notice tone="bad" alert>
      {formErrorDetail}
    </Notice>
  );
}

export function NoStatusChange() {
  const { statusChoices } = useProps<Props>();
  return statusChoices.targets.length === 0 && <p className="text-sm text-muted">{t("status.none")}</p>;
}
