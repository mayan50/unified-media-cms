/** Pure numeric segments (e.g. `/3541069542321030618/3565185804659590913`) are opaque cloud locators, not user-readable names. */
export function isOpaqueNumericLocator(path: string | null | undefined): boolean {
  return /^\/?\d+(?:\/\d+)*\/?$/.test(path ?? '')
}
