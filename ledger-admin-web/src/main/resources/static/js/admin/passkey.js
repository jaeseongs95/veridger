// SPDX-License-Identifier: AGPL-3.0-or-later

// The passkey ceremonies of the admin pages, with the browser's WebAuthn API. The endpoints of Spring Security's WebAuthn
// support are webauthn/authenticate/options, login/webauthn, webauthn/register/options and webauthn/register; those of the
// re-authentication of a sensitive action are reauth/passkey/options and reauth/passkey/verify. All are inside the
// application (appUrl). Every byte string travels as base64url.

import { appBase, appUrl, internalPath } from "./dom.js";
import { visit } from "./navigation.js";
import { partChanged } from "./parts.js";
import { whileWaiting } from "./progress.js";

const b64 = {
  encode(buffer) {
    let text = "";
    new Uint8Array(buffer).forEach((byte) => { text += String.fromCharCode(byte); });
    return window.btoa(text).replace(/=/g, "").replace(/\+/g, "-").replace(/\//g, "_");
  },
  decode(value) {
    const text = window.atob(value.replace(/-/g, "+").replace(/_/g, "/"));
    const bytes = new Uint8Array(text.length);
    for (let i = 0; i < text.length; i++) { bytes[i] = text.charCodeAt(i); }
    return bytes.buffer;
  }
};

const meta = (name) => {
  const element = document.querySelector('meta[name="' + name + '"]');
  return element ? element.content : null;
};
const passkeyStatus = () => document.getElementById("passkey-status");

function clearStatus() {
  const status = passkeyStatus();
  if (!status) { return; }
  status.hidden = true;
  status.textContent = "";
}

function show(text) {
  const status = passkeyStatus();
  const resolved = text || (status ? status.dataset.failed : "Failed");
  if (!status) { return; }
  status.textContent = resolved;
  status.hidden = false;
  const reducedMotion = typeof window.matchMedia === "function"
    && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  status.scrollIntoView({ behavior: reducedMotion ? "auto" : "smooth", block: "nearest" });
  status.focus();
}

function friendlyMessage(failure) {
  const status = passkeyStatus();
  if (failure && (failure.name === "NotAllowedError" || failure.name === "AbortError")) {
    return (status && status.dataset.cancelled) || (status && status.dataset.failed) || "Cancelled";
  }
  if (failure && failure.httpStatus === 401) {
    return (status && status.dataset.unauthorized) || (status && status.dataset.failed) || "Failed";
  }
  if (failure && failure.httpStatus === 403) {
    return (status && status.dataset.forbidden) || (status && status.dataset.failed) || "Failed";
  }
  return (status && status.dataset.failed) || "Failed";
}

async function post(path, body) {
  const headers = { "Content-Type": "application/json", "Accept": "application/json" };
  const csrfHeader = meta("_csrf_header");
  if (csrfHeader && meta("_csrf")) { headers[csrfHeader] = meta("_csrf"); }
  return whileWaiting(async () => {
    const response = await fetch(appUrl(path), {
      method: "POST",
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      credentials: "same-origin"
    });
    if (!response.ok) {
      const err = new Error("Passkey request failed");
      err.httpStatus = response.status;
      throw err;
    }
    return response.json();
  });
}

const descriptors = (list) => (list || []).map((entry) => ({ ...entry, id: b64.decode(entry.id) }));

/** The options of the server, whose byte strings are base64url text, as the browser takes them for a sign-in. */
function requestOptions(options) {
  return /** @type {PublicKeyCredentialRequestOptions} */ ({
    ...options,
    challenge: b64.decode(options.challenge),
    allowCredentials: descriptors(options.allowCredentials)
  });
}

/** The options of the server, whose byte strings are base64url text, as the browser takes them for a new passkey. */
function creationOptions(options) {
  return /** @type {PublicKeyCredentialCreationOptions} */ ({
    ...options,
    user: { ...options.user, id: b64.decode(options.user.id) },
    challenge: b64.decode(options.challenge),
    excludeCredentials: descriptors(options.excludeCredentials)
  });
}

async function assertion(optionsPath) {
  const credential = await navigator.credentials.get({ publicKey: requestOptions(await post(optionsPath)) });
  const response = credential.response;
  return {
    credential,
    body: {
      id: credential.id,
      rawId: b64.encode(credential.rawId),
      response: {
        authenticatorData: b64.encode(response.authenticatorData),
        clientDataJSON: b64.encode(response.clientDataJSON),
        signature: b64.encode(response.signature),
        userHandle: response.userHandle ? b64.encode(response.userHandle) : undefined
      },
      credType: credential.type,
      authenticatorAttachment: credential.authenticatorAttachment
    }
  };
}

/**
 * What the server answers to a passkey sign-in.
 * @typedef {Object} SignInResult
 * @property {boolean} authenticated
 * @property {string} redirectUrl the page asked for before the sign-in
 */

async function signIn() {
  const { credential, body } = await assertion("webauthn/authenticate/options");
  /** @type {SignInResult} */
  const result = await post("login/webauthn", { ...body, clientExtensionResults: credential.getClientExtensionResults() });
  if (!(result && result.authenticated && result.redirectUrl)) { throw new Error("Passkey sign-in was not accepted"); }
  // the page asked for before the sign-in, when it is one of this origin
  window.location.assign(internalPath(result.redirectUrl) ?? appBase());
}

// Brings {@code url} after a ceremony. The button stays busy until its part of the page comes anew.
function showResult(url, button) {
  partChanged(button);
  return visit(url, button) ? null : "reset";
}

async function register(label, button) {
  const credential = await navigator.credentials.create({
    publicKey: creationOptions(await post("webauthn/register/options"))
  });
  const response = credential.response;
  const result = await post("webauthn/register", {
    publicKey: {
      credential: {
        id: credential.id,
        rawId: b64.encode(credential.rawId),
        response: {
          attestationObject: b64.encode(response.attestationObject),
          clientDataJSON: b64.encode(response.clientDataJSON),
          transports: response.getTransports ? response.getTransports() : []
        },
        type: credential.type,
        clientExtensionResults: credential.getClientExtensionResults(),
        authenticatorAttachment: credential.authenticatorAttachment
      },
      label
    }
  });
  if (!(result && result.success)) { throw new Error("Passkey registration was not accepted"); }
  return showResult(appUrl("passkeys?success"), button);
}

async function reauthPasskey(button) {
  const { body } = await assertion("reauth/passkey/options");
  const result = await post("reauth/passkey/verify", body);
  if (!(result && result.verified)) { throw new Error("Passkey confirmation was not accepted"); }
  const statusId = button ? button.dataset.reauthStatus : null;
  const target = statusId ? document.getElementById(statusId) : null;
  if (target) {
    target.textContent = target.dataset.confirmedText || "Confirmed";
    return "reset";
  }
  return showResult(new URL(window.location.href), button);
}

function resetButton(button, originalText) {
  button.dataset.busy = "false";
  button.disabled = false;
  button.removeAttribute("aria-busy");
  if (originalText !== null) { button.textContent = originalText; }
}

async function withBusy(button, task, busyLabel) {
  if (button && button.dataset.busy === "true") { return; }
  clearStatus();
  const originalText = button ? button.textContent : null;
  if (button) {
    button.dataset.busy = "true";
    button.disabled = true;
    button.setAttribute("aria-busy", "true");
    if (busyLabel) { button.textContent = busyLabel; }
  }
  try {
    const done = await task();
    if (done === "reset" && button) { resetButton(button, originalText); }
  } catch (failure) {
    console.error(failure);
    show(friendlyMessage(failure));
    if (button) { resetButton(button, originalText); }
  }
}

/** Binds the sign-in, registration and re-authentication buttons of the page; without WebAuthn they are disabled. */
export function connectPasskeys(signal) {
  const status = passkeyStatus();
  const signInButton = document.getElementById("passkey-signin");
  const registerButton = document.getElementById("passkey-register");
  const reauthButtons = document.querySelectorAll("[data-reauth-passkey]");
  const needsPasskey = Boolean(signInButton || registerButton || reauthButtons.length > 0);

  if (!window.PublicKeyCredential) {
    if (needsPasskey) {
      if (signInButton) { signInButton.disabled = true; }
      if (registerButton) { registerButton.disabled = true; }
      reauthButtons.forEach((btn) => { btn.disabled = true; });
      show(status ? (status.dataset.unsupported || status.dataset.failed) : null);
    }
    return;
  }

  const busyText = status ? status.dataset.busy : null;

  if (signInButton) {
    signInButton.addEventListener("click", () => withBusy(signInButton, signIn, busyText), { signal });
  }
  if (registerButton) {
    registerButton.addEventListener("click", () => withBusy(registerButton, () => {
      const labelInput = document.getElementById("passkey-label");
      return register(labelInput ? labelInput.value : "", registerButton);
    }, busyText), { signal });
  }
  reauthButtons.forEach((button) => {
    button.addEventListener("click", () => withBusy(button, () => reauthPasskey(button), busyText), { signal });
  });
}
