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
type MakeElement = (this: Document, name: string, options?: ElementCreationOptions) => HTMLElement;
// read without naming its overloads: only the one for the tags that HTML retired is deprecated, not the method
const makeElement = Reflect.get(Document.prototype, "createElement") as MakeElement;
const makeKnownElement: MakeElement = function (name, options) {
  const element = makeElement.call(this, name, options);
  if (name === "search") Object.setPrototypeOf(element, HTMLElement.prototype);
  return element;
};
Object.defineProperty(Document.prototype, "createElement", { value: makeKnownElement, configurable: true, writable: true });
window.matchMedia ??= ((query: string) => ({ matches: false, media: query, addEventListener() {}, removeEventListener() {} })) as unknown as typeof window.matchMedia;

afterEach(closePage);
