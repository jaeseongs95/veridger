// SPDX-License-Identifier: AGPL-3.0-or-later
// Stands beside every page: that a page is being loaded, for a screen reader, and a request that failed.
import { router } from "@inertiajs/react";
import { useEffect, useState } from "react";
import { X } from "lucide-react";
import { t } from "@/lib/i18n";
import { usePageState } from "@/lib/page-state";
import { isAhead, retry } from "@/lib/page-visits";
import { tellTrouble, useTrouble } from "@/lib/trouble";
import { Button } from "./button";
import { refusalClaimed } from "./refusal";
import { Notice } from "./status";

/** As long as the bar at the top waits before it shows. */
const LOADING_MS = 200;

function useLoading(): boolean {
  const [loading, setLoading] = useState(false);
  useEffect(() => {
    let timer = 0;
    const end = () => {
      window.clearTimeout(timer);
      setLoading(false);
    };
    const stops = [
      router.on("start", ({ detail: { visit } }) => {
        if (isAhead(visit) || visit.cancelled) return;
        end();
        if (visit.method === "get") timer = window.setTimeout(() => setLoading(true), LOADING_MS);
      }),
      router.on("finish", ({ detail: { visit } }) => void (isAhead(visit) || end())),
      end,
    ];
    return () => stops.forEach((stop) => stop());
  }, []);
  return loading;
}

/** The live regions keep `aria-live`, so that an open dialog does not hide them from a screen reader. */
export function RequestTrouble() {
  const trouble = useTrouble();
  const loading = useLoading();
  const { standing } = usePageState();
  // the form that was sent tells it itself
  const shown = trouble && !(trouble.write && refusalClaimed());
  return (
    <>
      <p aria-live="polite" className="sr-only">
        {standing === "checking" ? t("navigation.checking") : loading && t("navigation.loading")}
      </p>
      <div aria-live="assertive" className="fixed inset-x-4 top-4 z-60 mx-auto max-w-120 empty:hidden">
        {shown && (
          <div className="rounded-md bg-surface shadow-pop">
            <Notice
              tone="bad"
              alert
              actions={
                <>
                  {trouble.key === "navigation.failed" && <Button onClick={retry}>{t("navigation.retry")}</Button>}
                  <Button look="ghost" label={t("common.close")} icon={<X />} onClick={() => tellTrouble(null)} />
                </>
              }
            >
              {t(trouble.key)}
            </Notice>
          </div>
        )}
      </div>
    </>
  );
}
