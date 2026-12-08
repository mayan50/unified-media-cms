/** Search-form defaults only. No persistence, field locking or changes to user-edited queries. */
export function bookSearchSeed(title: string | undefined, author: string | undefined): {title:string;author:string} {
  let value=(title||'').trim().replace(/\.(txt|epub|pdf|docx|mobi|azw3)$/i,'')
  const labelled=/^(.*?)(?:作者|著者|Author)\s*[:：]\s*(.+)$/i.exec(value)
  const inferredAuthor=labelled?.[2]?.trim()||''
  if(labelled)value=labelled[1]!.trim()
  // Remove complete, explicitly known packaging groups, not words inside a real title.
  const edition=/^(?:精校版?|校对版?|全本|全集|完结|已完结|完本|全文完|正文完|番外完?|含番外|无删减|未删减|无广告|TXT|EPUB|[+＋、,，\s])+$/i
  value=value.replace(/（[^）]*）|\([^)]*\)|\[[^\]]*\]|【[^】]*】/g,group=>edition.test(group.slice(1,-1).trim())?'':group).trim()
  return {title:value,author:author?.trim()||inferredAuthor}
}
