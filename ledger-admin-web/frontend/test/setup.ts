// SPDX-License-Identifier: AGPL-3.0-or-later
// What the browsers have and jsdom does not.
import { afterEach, vi } from "vitest";
import { closePage } from "./page";

class Observer {
  observe() {}
  unobserve() {}
  disconnect() {}
  takeRecords() {
    return [];
  }
}

vi.stubGlobal("ResizeObserver", Observer);
vi.stubGlobal("IntersectionObserver", Observer);
vi.stubGlobal("scrollTo", () => {});
Element.prototype.scrollIntoView ??= () => {};
Element.prototype.scrollTo ??= () => {};
Element.prototype.getAnimations ??= () => [];
// jsdom does not know the search element yet, so React would tell of an unknown tag
const createElement = Document.prototype.createElement;
Document.prototype.createElement = function (this: Document, name: string, options?: ElementCreationOptions) {
  const element = createElement.call(this, name, options);
  if (name === "search") Object.setPrototypeOf(element, HTMLElement.prototype);
  return element;
} as typeof createElement;
window.matchMedia ??= ((query: string) => ({ matches: false, media: query, addEventListener() {}, removeEventListener() {} })) as unknown as typeof window.matchMedia;

afterEach(closePage);
