/** Presentation only: stored execution snapshots and custom labels are unchanged. */
export function nodeDisplayLabel(label: string, t: (key: string) => string): string {
  const known: Record<string, string> = { '补齐默认封面': 'cover', '资产选择与组装': 'select', '元数据合并': 'metadata', '发布规划': 'plan', '资产发布': 'save' }
  return known[label] ? t(`nodePresentation.${known[label]}`) : label
}
