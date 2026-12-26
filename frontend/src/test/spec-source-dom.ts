/**
 * jsdom stubs for the spec-source tests. stubWidth picks the table (wide) or the cards (narrow) in ResponsiveTable.
 * stubRadixSelectApis fills in the APIs Radix Select calls when it opens. Call it once at the top of a test file.
 */
export function stubWidth(wide: boolean) {
  window.matchMedia = ((query: string) => ({
    matches: wide && /min-width:\s*768px/.test(query),
    media: query,
    addEventListener: () => {},
    removeEventListener: () => {},
  })) as unknown as typeof window.matchMedia;
}

export function stubRadixSelectApis() {
  Element.prototype.hasPointerCapture = () => false;
  Element.prototype.releasePointerCapture = () => {};
  Element.prototype.scrollIntoView = () => {};
}
