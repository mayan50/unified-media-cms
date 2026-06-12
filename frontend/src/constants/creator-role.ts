/**
 * 创作者角色枚举常量 — 与后端 CreatorRole 枚举一一对应。
 *
 * 用途：
 * - 逻辑判断：if (creator.role === CreatorRole.AUTHOR)
 * - 展示翻译：dictStore.getLabel('CreatorRole', creator.role)
 * - 下拉选项：dictStore.getOptions('CreatorRole')
 */
export const CreatorRole = {
  AUTHOR: 'AUTHOR',
  TRANSLATOR: 'TRANSLATOR',
  ILLUSTRATOR: 'ILLUSTRATOR',
  EDITOR: 'EDITOR',
} as const

export type CreatorRoleValue = typeof CreatorRole[keyof typeof CreatorRole]
