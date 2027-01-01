// SPDX-License-Identifier: AGPL-3.0-or-later
import { KeyRound } from "lucide-react";
import { useState } from "react";
import { t } from "@/lib/i18n";
import { passkeyErrorKey, passkeysSupported } from "@/lib/passkey";
import { Button, type Look } from "./button";
import { Lock } from "./lock";
import { Notice } from "./status";

/** Runs a passkey ceremony and tells why it did not end. */
export function PasskeyButton({
  children,
  run,
  look = "secondary",
  className,
}: {
  children: string;
  run: () => Promise<void>;
  look?: Look;
  className?: string;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(passkeysSupported() ? null : "passkey.unsupported");
  const press = async () => {
    setBusy(true);
    setError(null);
    try {
      await run();
    } catch (failure) {
      console.error("the passkey could not be used", failure);
      setError(passkeyErrorKey(failure));
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="grid gap-3">
      <Lock className="contents">
        <Button
          look={look}
          icon={<KeyRound />}
          disabled={busy || !passkeysSupported()}
          aria-busy={busy}
          onClick={press}
          className={className}
        >
          {busy ? t("passkey.busy") : children}
        </Button>
      </Lock>
      {/* the words of a button that cannot be pressed are not told when they change */}
      <output className="sr-only">{busy && t("passkey.busy")}</output>
      {error && (
        <Notice tone="bad" alert>
          {t(error)}
        </Notice>
      )}
    </div>
  );
}
