// A draft carries explicit input paths to the existing organizer. Backend revalidates every entry.
export interface FileSelection {nodeId:string;directory:string;paths:string[];returnTo:string;wholeDirectory?:true;names?:Record<string,string>;directoryLabel?:string;stagedUpload?:true}
const PREFIX='file-selection:'
export function storeFileSelection(value:FileSelection):string{
  const key=crypto.randomUUID();sessionStorage.setItem(PREFIX+key,JSON.stringify(value));return key
}
export function forgetFileSelection(key:unknown){
  if(typeof key==='string')sessionStorage.removeItem(PREFIX+key)
}
export const isOrganizerAudioFile=(name:string)=>/\.(mp3|m4b)$/i.test(name)
export function readFileSelection(key:unknown):FileSelection|null{
  if(typeof key!=='string'||!/^[a-f0-9-]{36}$/.test(key))return null
  try{const value=JSON.parse(sessionStorage.getItem(PREFIX+key)??'null')
    if(!value||typeof value.nodeId!=='string'||typeof value.directory!=='string'||!Array.isArray(value.paths)
      ||(value.wholeDirectory===true?value.paths.length!==0:value.paths.length<1||value.paths.length>200)||!value.paths.every((p:unknown)=>typeof p==='string'&&p.length>0)
      ||typeof value.returnTo!=='string'||value.returnTo.split('?')[0]!=='/workshop/files')return null
    if(value.names!==undefined&&(!value.names||typeof value.names!=='object'||Array.isArray(value.names)||!Object.entries(value.names).every(([path,name])=>value.paths.includes(path)&&typeof name==='string'&&name.length>0&&name.length<=255)))return null
    if(value.directoryLabel!==undefined&&(typeof value.directoryLabel!=='string'||value.directoryLabel.length>8192))return null
    if(value.stagedUpload!==undefined&&(value.stagedUpload!==true||value.wholeDirectory))return null
    return value
  }catch{return null}
}
