export type IntervalUnit = 'minutes' | 'hours' | 'days'
export const intervalFactors: Record<IntervalUnit, number> = { minutes: 1, hours: 60, days: 1440 }
export const intervalMaximum = (unit: IntervalUnit) => 10080 / intervalFactors[unit]
export function intervalMinutes(value: unknown, unit: IntervalUnit): number | null {
  const amount = typeof value === 'number' || typeof value === 'string' ? Number(value) : NaN
  const minutes = amount * intervalFactors[unit]
  return Number.isSafeInteger(amount) && amount >= 1 && minutes <= 10080 ? minutes : null
}
export function displayInterval(minutes: number): { value: number; unit: IntervalUnit } {
  if (minutes > 0 && minutes % 1440 === 0) return { value: minutes / 1440, unit: 'days' }
  if (minutes > 0 && minutes % 60 === 0) return { value: minutes / 60, unit: 'hours' }
  return { value: minutes, unit: 'minutes' }
}
