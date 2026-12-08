import type {AssetSummaryDTO} from '@/api/types'

export interface LibrarySearchCriteria { query: string; categories: string[]; tags: string[] }
export function searchTerms(values: unknown): string[] {
  if (!Array.isArray(values)) return []
  const seen = new Set<string>()
  return values.filter((value): value is string => typeof value === 'string').map(value=>value.trim()).filter(value=>{
    const key=searchKey(value);if(!key||seen.has(key))return false;seen.add(key);return true
  })
}
export function matchesSearchFacets(asset: AssetSummaryDTO, criteria: LibrarySearchCriteria): boolean {
  const categories=new Set((asset.categoryNames||[]).map(searchKey)),tags=new Set((asset.tagNames||[]).map(searchKey))
  return (!criteria.categories.length||criteria.categories.some(value=>categories.has(searchKey(value))))&&criteria.tags.every(value=>tags.has(searchKey(value)))
}

export function searchKey(value:string|null|undefined){return (value||'').normalize('NFKC').toLowerCase().replace(/[《》〈〉]/g,'').replace(/\s+/g,' ').trim()}
export function authorNames(asset:AssetSummaryDTO){return asset.authorNames??(asset.authors?[asset.authors]:[])}
export function searchScore(asset:AssetSummaryDTO,query:string):number{
  const q=searchKey(query);if(!q)return 0
  const title=searchKey(asset.title),authors=authorNames(asset).map(searchKey),categories=(asset.categoryNames||[]).map(searchKey),tags=(asset.tagNames||[]).map(searchKey)
  let score=title===q?10000:title.startsWith(q)?8000:title.includes(q)?6000:0
  for(const term of q.split(' ')){
    const value=title===term?1000:title.includes(term)?700:authors.includes(term)?450:authors.some(name=>name.includes(term))?300:categories.includes(term)?120:categories.some(name=>name.includes(term))?80:tags.includes(term)?100:tags.some(name=>name.includes(term))?60:0
    if(!value)return -1
    score+=value
  }
  return score
}

/** Map normalized matches back to original text; all parts stay escaped Vue text, never HTML. */
export function matchedText(text:string,query:string):{text:string;match:boolean}[]{
  const terms=searchKey(query).split(' ').filter(Boolean);if(!terms.length)return [{text,match:false}]
  let normalized='',offset=0;const starts:number[]=[],ends:number[]=[]
  for(const character of text){
    const value=character.normalize('NFKC').toLowerCase().replace(/[《》〈〉]/g,'')
    for(let i=0;i<value.length;i++){starts.push(offset);ends.push(offset+character.length)}
    normalized+=value;offset+=character.length
  }
  const ranges:{start:number;end:number}[]=[]
  for(const term of terms){let start=normalized.indexOf(term);while(start>=0){ranges.push({start:starts[start]!,end:ends[start+term.length-1]!});start=normalized.indexOf(term,start+term.length)}}
  ranges.sort((a,b)=>a.start-b.start);const merged:{start:number;end:number}[]=[]
  for(const range of ranges){const last=merged.at(-1);if(last&&range.start<=last.end)last.end=Math.max(last.end,range.end);else merged.push({...range})}
  const parts:{text:string;match:boolean}[]=[];let cursor=0
  for(const range of merged){if(range.start>cursor)parts.push({text:text.slice(cursor,range.start),match:false});parts.push({text:text.slice(range.start,range.end),match:true});cursor=range.end}
  if(cursor<text.length)parts.push({text:text.slice(cursor),match:false});return parts
}
