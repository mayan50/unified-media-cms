type Source = {source:string;identifier:string;url?:string|null}
const sources:Record<string,{label:string;platform?:string;url?:(id:string)=>string}>={
 jjwxc:{label:'晋江文学城',platform:'晋江文学城',url:id=>`https://www.jjwxc.net/onebook.php?novelid=${id}`},
 douban:{label:'豆瓣图书',url:id=>`https://book.douban.com/subject/${id}/`},
 qidian:{label:'起点中文网'},changpei:{label:'长佩文学'},fanqie:{label:'番茄小说'},zongheng:{label:'纵横中文网'},
 bookwalker:{label:'BOOK☆WALKER'},weread:{label:'微信读书'},openlibrary:{label:'Open Library'},googlebooks:{label:'Google Books'},
 qimao:{label:'七猫中文网'},qqreading:{label:'QQ阅读'},'seventeen-k':{label:'17K小说网'},nlc:{label:'国家图书馆'},commercialpress:{label:'商务印书馆'},
 book_identity:{label:'文件资料'},book_metadata:{label:'文件资料'},'book-metadata':{label:'文件资料'},basic_metadata:{label:'文件资料'},
 basic_metadata_rules:{label:'本地识别'},basic_metadata_model:{label:'AI 辅助识别'},'book-content-analysis':{label:'AI 文本分析'},book_content_analysis:{label:'AI 文本分析'},
 isbn:{label:'ISBN'},isbn13:{label:'ISBN-13'},isbn10:{label:'ISBN-10'},
}
export function sourceLabel(source:string){return sources[source.toLowerCase()]?.label??source}
export function sourceUrl(source:Source):string|null{
 if(source.url){try{const url=new URL(source.url);if(['https:','http:'].includes(url.protocol)&&!url.username&&!url.password)return url.href}catch{/* Invalid links remain plain text. */}}
 const definition=sources[source.source.toLowerCase()]
 return definition?.url&&/^\d+$/.test(source.identifier)?definition.url(source.identifier):null
}
/** Temporary presentation rule agreed with the user: ISBN means a published edition.
 * This does not decide identity, group membership or body ownership. */
export function isSerialPlatform(_publisher:string|null|undefined,ids:Source[],isbn?:unknown){
 return !(typeof isbn==='string'&&isbn.trim())&&!ids.some(id=>/^isbn(?:10|13)?$/i.test(id.source)&&!!id.identifier?.trim())
}
