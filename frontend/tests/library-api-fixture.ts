import {matchesSearchFacets,searchScore,searchKey,authorNames} from '../src/utils/librarySearch'
import type {AssetSummaryDTO} from '../src/api/types'
/** The paginated HTTP contract; fixtures still supply their own books, failures and delays. */
export function libraryApiResponse(url:URL,raw:unknown){
 if(!['/api/assets/query','/api/assets/facets'].includes(url.pathname))return null
 if(!Array.isArray(raw))return raw
 const books=raw as AssetSummaryDTO[],p=url.searchParams
 if(url.pathname.endsWith('/facets')){
  const scoped=books.filter(b=>!p.get('type')||b.mediaType===p.get('type'))
  const terms=(field:'categoryNames'|'tagNames')=>{const values=new Map<string,{value:string;count:number}>();for(const b of scoped)for(const value of new Set(b[field]||[])){const key=searchKey(value),old=values.get(key);if(key)values.set(key,{value,count:(old?.count||0)+1})}return [...values.values()].sort((a,b)=>b.count-a.count||a.value.localeCompare(b.value)).map(x=>x.value)}
  return {categories:terms('categoryNames'),tags:terms('tagNames'),completionStatuses:[...new Set(scoped.map(b=>b.completionStatus).filter(Boolean))],mediaTypes:[...new Set(books.map(b=>b.mediaType).filter(Boolean))]}
 }
 const criteria={query:p.get('q')||'',categories:p.getAll('categories'),tags:p.getAll('tags')}
 let items=books.filter(b=>(!p.get('type')||b.mediaType===p.get('type'))&&(!p.has('author')||authorNames(b).map(searchKey).includes(searchKey(p.get('author'))))&&matchesSearchFacets(b,criteria)&&searchScore(b,criteria.query)>=0&&(!p.get('completion')||b.completionStatus===p.get('completion'))&&(!p.get('reading')||(b.readingStatus||'none')===p.get('reading')))
 const ids=p.getAll('ids');if(ids.length)items=items.filter(b=>ids.includes(b.id))
 const direction=p.get('direction')==='desc'||(!p.has('direction')&&p.get('sort')==='recent')?-1:1
 const compare=(a:AssetSummaryDTO,b:AssetSummaryDTO)=>a.title.localeCompare(b.title,'zh-CN')||a.id.localeCompare(b.id)
 if(p.get('sort')==='recent')items.sort((a,b)=>((Date.parse(a.createdAt||'')||0)-(Date.parse(b.createdAt||'')||0))*direction||a.id.localeCompare(b.id))
 else if(p.get('sort')==='words')items.sort((a,b)=>((a.wordCount||0)-(b.wordCount||0))*direction||compare(a,b))
 else if(p.get('sort')==='author')items.sort((a,b)=>(a.authors||'').localeCompare(b.authors||'')*direction||compare(a,b))
 else if(p.get('sort')==='title')items.sort((a,b)=>compare(a,b)*direction)
 else items.sort((a,b)=>searchScore(b,criteria.query)-searchScore(a,criteria.query)||compare(a,b))
 const page=Number(p.get('page')||0),size=Number(p.get('size')||30)
 return {items:items.slice(page*size,(page+1)*size),total:items.length,page,size}
}
