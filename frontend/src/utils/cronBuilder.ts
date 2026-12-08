export type CronFieldMode = 'every'|'range'|'step'|'specific'|'custom'|'unspecified'|'last'|'weekday'|'lastWeekday'|'nth'|'lastOfWeek'
export interface CronFieldDraft {mode:CronFieldMode;start:number;end:number;step:number;values:number[];raw:string;nth:number}
export const cronFieldBounds = [[0,59],[0,59],[0,23],[1,31],[1,12],[0,6]] as const
const weekdays:Record<string,number>={SUN:0,MON:1,TUE:2,WED:3,THU:4,FRI:5,SAT:6}
const months:Record<string,number>={JAN:1,FEB:2,MAR:3,APR:4,MAY:5,JUN:6,JUL:7,AUG:8,SEP:9,OCT:10,NOV:11,DEC:12}
export function parseCronField(token:string,index:number):CronFieldDraft {
 const [min,max]=cronFieldBounds[index]!
 const draft:CronFieldDraft={mode:'custom',start:min,end:max,step:1,values:[min],raw:token,nth:1}
 const names=index===5?weekdays:index===4?months:{}
 const numeric=token.toUpperCase().replace(/[A-Z]{3}/g,name=>String(names[name]??name))
 if(token==='*')draft.mode='every'
 else if(token==='?'&&(index===3||index===5))draft.mode='unspecified'
 else if(index===3&&token==='L')draft.mode='last'
 else if(index===3&&token==='LW')draft.mode='lastWeekday'
 else if(index===3&&/^\d+W$/.test(token)){draft.mode='weekday';draft.start=Number(token.slice(0,-1))}
 else if(index===5&&/^\d#[1-5]$/.test(numeric)){draft.mode='nth';draft.start=Number(numeric[0]);draft.nth=Number(numeric[2])}
 else if(index===5&&/^\dL$/.test(numeric)){draft.mode='lastOfWeek';draft.start=Number(numeric[0])}
 else if(/^\d+-\d+$/.test(numeric)){draft.mode='range';[draft.start,draft.end]=numeric.split('-').map(Number) as [number,number]}
 else if(/^(\d+|\*)\/\d+$/.test(numeric)){draft.mode='step';const [start,step]=numeric.split('/');draft.start=start==='*'?min:Number(start);draft.step=Number(step)}
 else if(/^\d+(,\d+)*$/.test(numeric)){draft.mode='specific';draft.values=[...new Set(numeric.split(',').map(Number))].sort((a,b)=>a-b)}
 // Sunday 7 and syntax not represented by the controls remain lossless manual values.
 if(serializeCronField(draft,index)===null)draft.mode='custom'
 return draft
}
export function serializeCronField(field:CronFieldDraft,index:number):string|null {
 const [min,max]=cronFieldBounds[index]!
 const valid=(n:number)=>Number.isInteger(n)&&n>=min&&n<=max
 switch(field.mode){
  case 'every':return '*'
  case 'unspecified':return index===3||index===5?'?':null
  case 'last':return index===3?'L':null
  case 'lastWeekday':return index===3?'LW':null
  case 'weekday':return index===3&&valid(field.start)?`${field.start}W`:null
  case 'nth':return index===5&&valid(field.start)&&Number.isInteger(field.nth)&&field.nth>=1&&field.nth<=5?`${field.start}#${field.nth}`:null
  case 'lastOfWeek':return index===5&&valid(field.start)?`${field.start}L`:null
  case 'range':return valid(field.start)&&valid(field.end)&&field.start<=field.end?`${field.start}-${field.end}`:null
  case 'step':return valid(field.start)&&Number.isInteger(field.step)&&field.step>=1&&field.step<=max-min+1?`${field.start}/${field.step}`:null
  case 'specific':return field.values.length&&field.values.every(valid)?[...new Set(field.values)].sort((a,b)=>a-b).join(','):null
  case 'custom':return field.raw.trim()&&!/\s/.test(field.raw.trim())?field.raw.trim():null
 }
}
