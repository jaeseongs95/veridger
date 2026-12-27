// SPDX-License-Identifier: AGPL-3.0-or-later

// The life of a page's features. The SPA navigation (navigation.js) changes the content of the page in place: before the change
// it sends "veridger:before-page", after it "veridger:page". A feature is connected to the page when it is shown and
// disconnected before the next one replaces it: it gets an AbortSignal that is aborted on the change. A part of the page that
// the next answer does not change stays (parts.js) and is connected again, so every listener a feature adds goes with the signal,
// also one on an element of the page, and so do its requests and timers; what it does to an element once, it does not do again
// (wasKept). A feature that fails to connect is reported as an error of the page and leaves the other features connected.

const connectors = [];
let current;

function connectOne(connect, ...args) {
  try {
    connect(...args);
  } catch (fault) {
    window.reportError(fault);
  }
}

/** Connects {@code connect(signal)} to every page, in the order of registration. */
export function onPage(connect) {
  connectors.push((signal) => connectOne(connect, signal));
}

/**
 * Connects {@code connect(element, signal)} to every element of a page that matches {@code selector} (a data attribute or
 * an id of the feature's markup), in document order.
 */
export function onElements(selector, connect) {
  connectors.push((signal) => {
    document.querySelectorAll(selector).forEach((element) => connectOne(connect, element, signal));
  });
}

function disconnect() {
  current?.abort();
  current = undefined;
}

function connect() {
  disconnect();
  current = new AbortController();
  const { signal } = current;
  for (const connector of connectors) {
    connector(signal);
  }
}

/** Connects the features to the page that is shown, and to each page the navigation shows later. */
export function start() {
  document.addEventListener("veridger:before-page", disconnect);
  document.addEventListener("veridger:page", connect);
  connect();
}
