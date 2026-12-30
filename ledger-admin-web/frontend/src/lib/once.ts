// SPDX-License-Identifier: AGPL-3.0-or-later
import { router } from "@inertiajs/react";
import { useEffect, useState } from "react";
import { useProps } from "./app";

/**
 * A value that the server shows once, such as a new secret. It is taken out of the page at once, because the browser keeps the
 * properties of a page for its back button; it stays on the screen until `forget`.
 */
export function useOnce<T>(name: string): { value: T | null; forget: () => void } {
  const given = useProps()[name] as T | null | undefined;
  const [value, setValue] = useState<T | null>(given ?? null);
  useEffect(() => {
    if (!given) return;
    setValue(given);
    router.replaceProp(name, null);
  }, [name, given]);
  return { value: given ?? value, forget: () => setValue(null) };
}
