// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Field, Input } from "@/ui/field";
import { daysFromNow } from "./model";

const QUICK = [
  { days: 7, key: "grants.expiry.7d" },
  { days: 30, key: "grants.expiry.30d" },
  { days: 90, key: "grants.expiry.90d" },
  { days: 0, key: "grants.expiry.never" },
];

/** The time of the server as the picker of the browser writes it, in the time zone of the browser. */
function toPicker(iso: string): string {
  const at = new Date(iso);
  if (!iso || Number.isNaN(at.getTime())) return "";
  return new Date(at.getTime() - at.getTimezoneOffset() * 60_000).toISOString().slice(0, 16);
}

const fromPicker = (local: string) => (local ? new Date(local).toISOString().replace(/\.\d{3}Z$/, "Z") : "");

export function ExpiryField({ value, onChange, error }: { value: string; onChange: (value: string) => void; error?: string }) {
  return (
    <div className="grid content-start gap-2">
      <Field label={t("grants.expires.short")} error={error}>
        {(control) => (
          <Input
            {...control}
            type="datetime-local"
            name="expiresAt"
            value={toPicker(value)}
            // a half-typed time reads as empty, which would mean "never": it is sent as it is not, so the server refuses it
            onChange={(event) => onChange(event.target.validity.badInput ? "invalid" : fromPicker(event.target.value))}
          />
        )}
      </Field>
      <div className="flex flex-wrap gap-2">
        {QUICK.map((quick) => (
          <Button key={quick.key} onClick={() => onChange(quick.days ? daysFromNow(quick.days) : "")}>
            {t(quick.key)}
          </Button>
        ))}
      </div>
    </div>
  );
}
