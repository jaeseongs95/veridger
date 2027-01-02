// SPDX-License-Identifier: AGPL-3.0-or-later
// The link of the pages: Inertia's, which also fetches the page ahead of the click.
import { Link as InertiaLink, router } from "@inertiajs/react";
import type { ComponentProps, TouchEvent } from "react";
import { mayFetchAhead } from "@/lib/connection";
import { startsSomething } from "@/lib/fetch-ahead";

type Props = Omit<ComponentProps<typeof InertiaLink>, "href"> & { href: string };

export function Link({ href, onTouchStart, ...rest }: Props) {
  const mayFetch = !startsSomething(href);
  // a touch screen makes up a pointer over what is touched, so the pointer counts only where there is a real one
  const hover = mayFetch && window.matchMedia("(hover: hover)").matches;
  const touch = (event: TouchEvent<Element>) => {
    onTouchStart?.(event as Parameters<NonNullable<Props["onTouchStart"]>>[0]);
    if (mayFetch && mayFetchAhead(true)) router.prefetch(href, { preserveState: rest.preserveState ?? false });
  };
  return <InertiaLink {...rest} href={href} prefetch={hover ? "hover" : false} onTouchStart={touch} />;
}
