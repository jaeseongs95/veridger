// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { useApp, useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { Refusal } from "@/lib/types";
import { Button } from "./button";
import { Notice } from "./status";
import { TextLink } from "./text";

// whether the form that was sent last shows its refusal itself; every new request starts without a claim
let claimed = false;
router.on("before", ({ detail: { visit } }) => {
  if (!visit.prefetch) claimed = false;
});

/** Called right after a form was sent: it shows a refusal beside its fields, so the page does not. */
export function claimRefusal(): void {
  claimed = true;
}

/** Called when the pages start: nothing was sent yet. */
export function forgetRefusal(): void {
  claimed = false;
}

export const refusalClaimed = (): boolean => claimed;

/** `data-refusal` marks where the focus goes when no input is at fault. */
export function RefusalNotice({ detail, outdated }: { detail: string; outdated?: boolean }) {
  const { reauthSpent } = useApp();
  const { formRefusalLink } = useProps<Refusal>();
  return (
    <div role="alert" tabIndex={-1} data-refusal="" className="outline-none">
      <Notice tone="bad" actions={outdated && <Button onClick={() => location.reload()}>{t("ui.reload")}</Button>}>
        <p>{detail}</p>
        {formRefusalLink && <TextLink href={formRefusalLink}>{t("refusal.unchecked")}</TextLink>}
        {reauthSpent && <p>{t("reauth.spent")}</p>}
      </Notice>
    </div>
  );
}

/** Why an action without a form of its own was refused, such as an item of a menu. Every page has it below its head. */
export function PageRefusal() {
  const { formErrorDetail, formOutdated } = useProps<Refusal>();
  return formErrorDetail && !claimed ? <RefusalNotice detail={formErrorDetail} outdated={formOutdated} /> : null;
}
