// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import type { Refusal } from "@/lib/types";
import { Button } from "./button";
import { Notice } from "./status";

// whether the form that was sent last shows its refusal itself; every new request starts without a claim
let claimed = false;
router.on("before", () => {
  claimed = false;
});

/** Called right after a form was sent: it shows a refusal beside its fields, so the page does not. */
export function claimRefusal(): void {
  claimed = true;
}

export const RefusalNotice = ({ detail, outdated }: { detail: string; outdated?: boolean }) => (
  <Notice tone="bad" alert actions={outdated && <Button onClick={() => location.reload()}>{t("ui.reload")}</Button>}>
    {detail}
  </Notice>
);

/** Why an action without a form of its own was refused, such as an item of a menu. Every page has it below its head. */
export function PageRefusal() {
  const { formErrorDetail, formOutdated } = useProps<Refusal>();
  return formErrorDetail && !claimed ? <RefusalNotice detail={formErrorDetail} outdated={formOutdated} /> : null;
}
