// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { t } from "@/lib/i18n";
import { useOnce } from "@/lib/once";
import { Button } from "@/ui/button";
import { Choice } from "@/ui/field";
import { Facts } from "@/ui/layout";
import { Notice } from "@/ui/status";
import { Code, CopyText } from "@/ui/text";
import type { CiProps } from "./types";

type Token = NonNullable<CiProps["createdCiToken"]>;

function Shown({ token, onClose }: { token: Token; onClose: () => void }) {
  const [saved, setSaved] = useState(false);
  return (
    <Notice tone="warn" alert title={t("ci.created.title")}>
      <div className="space-y-3">
        <Facts
          items={[
            [t("ci.tokens.label"), token.label],
            [t("ci.tokens.prefix"), <Code>{`${token.prefix}…`}</Code>],
            [t("ci.created.token"), <CopyText text={token.rawToken} name={t("ci.created.token")} className="rounded-md border bg-surface px-2 py-1" />],
          ]}
        />
        <p>{t("ci.created.warning")}</p>
        <div className="flex flex-wrap items-center gap-4">
          <Choice label={t("ci.created.saved")} checked={saved} onChange={(event) => setSaved(event.target.checked)} />
          <Button disabled={!saved} onClick={onClose}>
            {t("common.close")}
          </Button>
        </div>
      </div>
    </Notice>
  );
}

/** A new token is shown only once; it stays until the owner says it is stored. */
export function CreatedToken() {
  const { value, forget } = useOnce<Token>("createdCiToken");
  return value && <Shown key={value.id} token={value} onClose={forget} />;
}
