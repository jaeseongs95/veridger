// SPDX-License-Identifier: AGPL-3.0-or-later
import { type ReactNode, useState } from "react";
import { t } from "@/lib/i18n";
import { Dialog } from "@/ui/dialog";
import { CodeEditor } from "./editor";
import { StateChange } from "./state-change";
import { codeKey, type CommonCode } from "./types";

type Open = { kind: "add"; group: string } | { kind: "edit" | "state"; code: CommonCode } | null;

/** The dialogs of the codes page and the ways to open them. */
export function useCodeDialogs(): { add: (group: string) => void; edit: (code: CommonCode) => void; changeState: (code: CommonCode) => void; dialogs: ReactNode } {
  const [open, setOpen] = useState<Open>(null);
  const close = () => setOpen(null);
  const retiring = open?.kind === "state" && open.code.state === "ACTIVE";
  return {
    add: (group) => setOpen({ kind: "add", group }),
    edit: (code) => setOpen({ kind: "edit", code }),
    changeState: (code) => setOpen({ kind: "state", code }),
    dialogs: (
      <>
        <Dialog
          open={open?.kind === "add" || open?.kind === "edit"}
          onClose={close}
          title={t(open?.kind === "edit" ? "codes.modal.editTitle" : "codes.modal.addTitle")}
          side
        >
          {open?.kind === "add" && <CodeEditor code={null} group={open.group} onSaved={close} />}
          {open?.kind === "edit" && <CodeEditor key={codeKey(open.code)} code={open.code} group={open.code.group} onSaved={close} />}
        </Dialog>
        <Dialog
          open={open?.kind === "state"}
          onClose={close}
          title={t(retiring ? "codes.modal.deactivateTitle" : "codes.modal.reactivateTitle")}
          description={t(retiring ? "codes.modal.deactivateDesc" : "codes.modal.reactivateDesc")}
        >
          {open?.kind === "state" && <StateChange code={open.code} onSaved={close} />}
        </Dialog>
      </>
    ),
  };
}
