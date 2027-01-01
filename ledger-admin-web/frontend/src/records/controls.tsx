// SPDX-License-Identifier: AGPL-3.0-or-later
import { Search, X } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { holdComposingEnter } from "@/lib/ime";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { Input } from "@/ui/field";

/** Searches when Enter is pressed (never while an input method still composes a letter) or when the text is cleared. */
export function SearchBox({ label, value, onSearch, className, live, example }: {
  label: string;
  /** How a value looks, such as an ID of the project, shown in the empty box after its name. */
  example?: string;
  value: string | null;
  onSearch: (text: string) => void;
  className?: string;
  /** Searches with every letter, for a list that is narrowed in the browser. */
  live?: boolean;
}) {
  const { touch } = useKit();
  const [text, setText] = useState(value ?? "");
  const input = useRef<HTMLInputElement>(null);
  useEffect(() => setText(value ?? ""), [value]);
  return (
    <search className={cx("relative block min-w-0", className)}>
      <form
        onKeyDown={holdComposingEnter}
        onSubmit={(event) => {
          event.preventDefault();
          onSearch(text.trim());
        }}
      >
        <Search aria-hidden="true" className="pointer-events-none absolute top-1/2 left-2.5 size-4 -translate-y-1/2 text-muted" />
        <Input
          ref={input}
          type="text"
          inputMode="search"
          enterKeyHint="search"
          aria-label={label}
          placeholder={example ? `${label} (${example})` : label}
          value={text}
          onChange={(event) => {
            setText(event.target.value);
            if (live) onSearch(event.target.value);
          }}
          className={cx(touch ? "pr-11 pl-9" : "pr-8 pl-8")}
        />
        {text && (
          <Button
            look="ghost"
            label={t("ui.clearSearch")}
            icon={<X />}
            className={cx("absolute top-0 right-0 rounded-l-none", !touch && "h-8")}
            onClick={() => {
              setText("");
              input.current?.focus();
              if (value) onSearch("");
            }}
          />
        )}
      </form>
    </search>
  );
}
