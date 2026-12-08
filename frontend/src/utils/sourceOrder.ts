/** UI order represents metadata precedence, not the order of network requests. */
export function orderedSources<T extends { id: string }>(sources: readonly T[], priorities: Record<string, number>): T[] {
  return [...sources].sort((a, b) => (priorities[b.id] ?? 0) - (priorities[a.id] ?? 0))
}

export function moveSource(order: readonly string[], id: string, target: number): string[] {
  const from = order.indexOf(id)
  if (from < 0 || !Number.isInteger(target) || target < 0 || target >= order.length) return [...order]
  const next = [...order]
  next.splice(from, 1)
  next.splice(target, 0, id)
  return next
}

/** Preserve saved values (including ties) unless the user actually changed order. */
export function prioritiesForOrder(order: readonly string[], original: readonly string[], saved: Record<string, number>): Record<string, number> {
  if (order.length === original.length && order.every((id, i) => id === original[i])) return { ...saved }
  if (order.length > 2001 || new Set(order).size !== order.length) throw new Error('Source order cannot be represented')
  const highest = Math.min(order.length - 1, 1000)
  return Object.fromEntries(order.map((id, i) => [id, highest - i]))
}
