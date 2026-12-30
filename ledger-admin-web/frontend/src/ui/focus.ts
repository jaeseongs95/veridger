// SPDX-License-Identifier: AGPL-3.0-or-later

/**
 * A ref for what appears because of what the person just did, in the place of what had the focus: a detail instead of its list, a
 * form instead of its button. It takes the focus once, when it appears.
 */
export const takeFocus = (element: HTMLElement | null) => element?.focus();
