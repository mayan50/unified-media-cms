export function audioDuration(millis: number) {
  const seconds = Math.floor(Math.max(0, millis) / 1000)
  const minutes = Math.floor(seconds / 60)
  const format = (value: number) => String(value).padStart(2, '0')
  if (minutes < 60) return `${minutes}:${format(seconds % 60)}`
  return `${Math.floor(minutes / 60)}:${format(minutes % 60)}:${format(seconds % 60)}`
}
