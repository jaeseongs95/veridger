// SPDX-License-Identifier: AGPL-3.0-or-later
import { usePage } from "@inertiajs/react";
import { MAIN_ID } from "@/devices/shared";
import SharedErrorPage from "../shared/error";

/**
 * The error page on a phone. The frame of a phone leaves the main part to the page of each screen, and this page has none of
 * its own: inside the menu it brings one, so that the way past the menu leads to the card. Without the menu the frame of the
 * entry pages holds the card in its main part already.
 */
export default function ErrorPage() {
  const { props } = usePage();
  if (SharedErrorPage.withoutMenu?.(props)) return <SharedErrorPage />;
  return (
    <main id={MAIN_ID} tabIndex={-1} className="px-4 pt-4 pb-28 outline-none">
      <SharedErrorPage />
    </main>
  );
}

ErrorPage.withoutMenu = SharedErrorPage.withoutMenu;
