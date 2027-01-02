// SPDX-License-Identifier: AGPL-3.0-or-later
// What is said about a page that is not current: that its check takes long, that it could not be checked, or that the session has
// ended.
import { t } from "@/lib/i18n";
import { usePageState } from "@/lib/page-state";
import { retry } from "@/lib/page-visits";
import { postOnce } from "@/lib/requests";
import { Button } from "./button";
import { Notice } from "./status";

/** Stays as long as the page could not be checked: it cannot be closed. */
export function NotChecked() {
  const { standing, slow, signedIn } = usePageState();
  // it takes no room, so that nothing moves under a pointer or a finger; a screen reader is told beside the pages (ui/trouble)
  if (slow) {
    return (
      <div aria-hidden="true" className="pointer-events-none sticky top-2 z-40 m-0 h-0">
        <p className="mx-auto w-fit max-w-[calc(100%-32px)] rounded-md bg-info-soft px-3 py-1 text-sm text-info shadow-pop">{t("navigation.checking")}</p>
      </div>
    );
  }
  if (standing !== "failed") return null;
  return (
    <div className="p-4">
      <Notice
        tone="warn"
        alert
        actions={
          <>
            <Button look="primary" onClick={retry}>
              {t("navigation.retry")}
            </Button>
            {signedIn && <Button onClick={() => postOnce("/logout")}>{t("nav.logout")}</Button>}
          </>
        }
      >
        {t("navigation.failed")}
      </Notice>
    </div>
  );
}

export function SessionExpired() {
  return (
    <div className="mx-auto w-full max-w-100">
      <Notice tone="bad" alert actions={<Button look="primary" onClick={() => location.reload()}>{t("navigation.signInAgain")}</Button>}>
        {t("navigation.expired")}
      </Notice>
    </div>
  );
}
