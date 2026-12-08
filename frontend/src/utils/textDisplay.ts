/**
 * 正文／简介的安全纯文本显示。
 *
 * 来源资料可能夹带 HTML（刮削简介常见 <p>、<br> 甚至 <script>），但页面只允许插值显示，
 * 绝不 v-html——原始资料原样保存在后端，这里只生成用于展示的纯文本段落。
 * 块级标签与换行标记转成换行，其余标签转成空格，实体解码后合并空白；
 * 与 LibraryHome.excerpt 的安全口径一致（剥离脚本/样式、去标签、解码实体），
 * 差别仅在本函数保留段落换行供 white-space: pre-line 渲染。
 */
const BLOCK_BREAK = /<\/?(?:p|div|section|article|br|li|ul|ol|h[1-6]|blockquote|tr|table|hr)\b[^>]*>/gi

export function plainTextParagraphs(value: string | null | undefined): string {
  if (!value) return ''
  return value
    .replace(/<(script|style)\b[^>]*>[\s\S]*?<\/\1>/gi, '')
    .replace(BLOCK_BREAK, '\n')
    .replace(/<[^>]*>/g, ' ')
    .replace(/&nbsp;|&#160;/gi, ' ')
    .replace(/&amp;/gi, '&')
    .replace(/&lt;/gi, '<')
    .replace(/&gt;/gi, '>')
    .replace(/&quot;/gi, '"')
    .replace(/&#39;|&apos;/gi, "'")
    .split('\n')
    .map(line => line.replace(/[ \t]+/g, ' ').trim())
    .filter((line, index, lines) => line !== '' || (index > 0 && lines[index - 1] !== ''))
    .join('\n')
    .replace(/^\n+|\n+$/g, '')
}
