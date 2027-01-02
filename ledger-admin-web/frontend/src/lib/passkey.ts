// SPDX-License-Identifier: AGPL-3.0-or-later
// The passkey ceremonies, with the WebAuthn API of the browser. The options and the answers travel as JSON in which every byte
// string is base64url text, as the WebAuthn support of Spring Security reads them.

import { ask } from "./ask";
import { forgetPages } from "./page-cache";
import { isOld } from "./page-state";

/** A request of a ceremony that the server refused. */
class RefusedRequest extends Error {
  constructor(readonly status: number) {
    super(`the server answered ${status}`);
  }
}

type Json = Record<string, unknown>;
interface Descriptor extends Omit<PublicKeyCredentialDescriptor, "id"> {
  id: string;
}

function encode(buffer: ArrayBuffer): string {
  const text = Array.from(new Uint8Array(buffer), (byte) => String.fromCharCode(byte)).join("");
  return btoa(text).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
}

const decode = (text: string): Uint8Array<ArrayBuffer> => Uint8Array.from(atob(text.replace(/-/g, "+").replace(/_/g, "/")), (letter) => letter.charCodeAt(0));

const descriptors = (list: Descriptor[] | undefined): PublicKeyCredentialDescriptor[] => (list ?? []).map((one) => ({ ...one, id: decode(one.id) }));

async function post<T>(path: string, csrf: string | null, body?: Json): Promise<T> {
  const headers: Record<string, string> = { "Content-Type": "application/json", Accept: "application/json" };
  if (csrf) headers["X-CSRF-TOKEN"] = csrf;
  // nothing is written from an old page, and this request does not pass the guard of the pages
  if (isOld()) throw new Error("the page has not been checked");
  // a write that does not pass through the pages: what was kept before it, or during it, may say something else now
  forgetPages();
  // in a sign-in a 401 says that the passkey is not the right one, not that a session has ended
  const send = path === "/login/webauthn" || path.startsWith("/webauthn/authenticate/") ? fetch : ask;
  const response = await send(path, { method: "POST", headers, body: body && JSON.stringify(body) }).finally(forgetPages);
  if (!response.ok) throw new RefusedRequest(response.status);
  return (await response.json()) as T;
}

/** Asks for a passkey and gives the signed answer as the server reads it. */
async function assertion(path: string, csrf: string | null): Promise<Json> {
  const options = await post<Json & { challenge: string; allowCredentials?: Descriptor[] }>(path, csrf);
  const credential = (await navigator.credentials.get({
    publicKey: { ...options, challenge: decode(options.challenge), allowCredentials: descriptors(options.allowCredentials) } as PublicKeyCredentialRequestOptions,
  })) as PublicKeyCredential;
  const response = credential.response as AuthenticatorAssertionResponse;
  return {
    id: credential.id,
    rawId: encode(credential.rawId),
    response: {
      authenticatorData: encode(response.authenticatorData),
      clientDataJSON: encode(response.clientDataJSON),
      signature: encode(response.signature),
      userHandle: response.userHandle ? encode(response.userHandle) : undefined,
    },
    credType: credential.type,
    authenticatorAttachment: credential.authenticatorAttachment,
    clientExtensionResults: credential.getClientExtensionResults(),
  };
}

/** Signs in and gives the address of the page that was asked for before the sign-in, when it is one of this server. */
export async function signInWithPasskey(csrf: string | null): Promise<string> {
  const result = await post<{ authenticated: boolean; redirectUrl?: string }>("/login/webauthn", csrf, await assertion("/webauthn/authenticate/options", csrf));
  if (!result.authenticated || !result.redirectUrl) throw new Error("the passkey was not accepted");
  const target = new URL(result.redirectUrl, location.origin);
  return target.origin === location.origin ? target.href : "/";
}

/** Confirms a sensitive action with the passkey of the owner. */
export async function confirmWithPasskey(csrf: string | null): Promise<void> {
  const { clientExtensionResults: _, ...answer } = await assertion("/reauth/passkey/options", csrf);
  const result = await post<{ verified: boolean }>("/reauth/passkey/verify", csrf, answer);
  if (!result.verified) throw new Error("the passkey was not accepted");
}

export async function registerPasskey(csrf: string | null, label: string): Promise<void> {
  const options = await post<Json & { challenge: string; user: Json & { id: string }; excludeCredentials?: Descriptor[] }>("/webauthn/register/options", csrf);
  const credential = (await navigator.credentials.create({
    publicKey: {
      ...options,
      challenge: decode(options.challenge),
      user: { ...options.user, id: decode(options.user.id) },
      excludeCredentials: descriptors(options.excludeCredentials),
    } as unknown as PublicKeyCredentialCreationOptions,
  })) as PublicKeyCredential;
  const response = credential.response as AuthenticatorAttestationResponse;
  const result = await post<{ success: boolean }>("/webauthn/register", csrf, {
    publicKey: {
      credential: {
        id: credential.id,
        rawId: encode(credential.rawId),
        response: { attestationObject: encode(response.attestationObject), clientDataJSON: encode(response.clientDataJSON), transports: response.getTransports() },
        type: credential.type,
        clientExtensionResults: credential.getClientExtensionResults(),
        authenticatorAttachment: credential.authenticatorAttachment,
      },
      label,
    },
  });
  if (!result.success) throw new Error("the passkey was not accepted");
}

export const passkeysSupported = () => "PublicKeyCredential" in window;

/** The key of the text that tells why a ceremony did not end. */
export function passkeyErrorKey(failure: unknown): string {
  if (failure instanceof DOMException && (failure.name === "NotAllowedError" || failure.name === "AbortError")) return "passkey.cancelled";
  if (failure instanceof RefusedRequest && failure.status === 401) return "passkey.unauthorized";
  if (failure instanceof RefusedRequest && failure.status === 403) return "passkey.forbidden";
  return "passkey.failed";
}
