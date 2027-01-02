// SPDX-License-Identifier: AGPL-3.0-or-later
// A request beside the pages (fetch). It notices that the sign-in has ended, as a request of a page does.
import { sessionEnded } from "./page-visits";

/** Whether the answer says that nobody is signed in. */
async function endsSession(response: Response): Promise<boolean> {
  if (response.redirected && new URL(response.url).pathname === "/login") return true;
  if (response.status !== 401) return false;
  // the one 401 of a person who is signed in: a passkey that was not accepted
  const problem = (await response
    .clone()
    .json()
    .catch(() => null)) as { code?: string } | null;
  return problem?.code !== "PASSKEY_ASSERTION_INVALID";
}

/** `fetch`, whose answer the caller reads as before. */
export async function ask(address: string, init?: RequestInit): Promise<Response> {
  const response = await fetch(address, init);
  if (await endsSession(response)) sessionEnded();
  return response;
}
