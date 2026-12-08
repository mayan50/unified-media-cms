import {parse} from 'vue/compiler-sfc'
import type {RootNode,TemplateChildNode,SimpleExpressionNode} from '@vue/compiler-dom'
import {relative} from 'node:path'
import type {Plugin} from 'vite'

// Acceptance-only annotations. Normal development and production builds do not
// include these attributes or the inventory file.
export function buttonAuditPlugin():Plugin {
 const inventory=new Map<string,unknown[]>()
 return {
  name:'acceptance-control-inventory',enforce:'pre',
  transform(source,id){
   if(!id.endsWith('.vue'))return
   const template=parse(source,{filename:id}).descriptor.template
   if(!template?.ast)return
   const file=relative(process.cwd(),id).replaceAll('\\','/')
   const controls:unknown[]=[],edits:{offset:number;attribute:string}[]=[]
   const direct=new Set(['v-btn','button','a','router-link','RouterLink','v-switch','v-checkbox','v-select','v-autocomplete','v-combobox','v-radio','v-slider','v-range-slider','v-text-field','v-textarea','v-file-input','v-tab','v-pagination','input','select','textarea','summary'])
   function walk(node:RootNode|TemplateChildNode|SimpleExpressionNode){
    if(node.type===1){
     const interactive=direct.has(node.tag)||node.props.some(prop=>
      prop.type===7&&prop.name==='on'&&prop.arg?.type===4&&['click','click:close'].includes(prop.arg.content))
     if(interactive){
      const key=`${file}:${node.loc.start.line}:${node.loc.start.column}`
      controls.push({id:key,file,line:node.loc.start.line,tag:node.tag,declaration:node.loc.source.slice(0,node.loc.source.indexOf('>')+1).replace(/\s+/g,' ').slice(0,450)})
      edits.push({offset:node.loc.start.offset+1+node.tag.length,attribute:` data-cms-audit="${key}"`})
     }
    }
    if('children' in node)for(const child of node.children??[])if(typeof child==='object'&&'type' in child)walk(child)
   }
   walk(template.ast);inventory.set(file,controls)
   for(const edit of edits.sort((a,b)=>b.offset-a.offset))source=source.slice(0,edit.offset)+edit.attribute+source.slice(edit.offset)
   return {code:source,map:null}
  },
  generateBundle(){this.emitFile({type:'asset',fileName:'control-inventory.json',source:JSON.stringify([...inventory.values()].flat(),null,2)})},
 }
}
