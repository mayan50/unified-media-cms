import {readFileSync} from 'node:fs'
import {createRequire} from 'node:module'
import {test} from 'node:test'
import assert from 'node:assert/strict'

const require=createRequire(import.meta.url),ts=require('typescript'),module={exports:{}}
const code=ts.transpileModule(readFileSync(new URL('../src/utils/taskProgress.ts',import.meta.url),'utf8'),
  {compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText
new Function('exports',code)(module.exports)
const {taskProgress,stageElapsedText}=module.exports

const base=(outcome,status='RUNNING',extra={})=>({
  id:'t',jobId:'j',runId:'r',filePath:'/x',assetId:null,status,scrapeStatus:null,
  lastCompletedNode:null,errorMessage:null,createdAt:'',updatedAt:'',organizationOutcome:outcome,...extra,
})
const info={format:'TXT',bytes:1,chapters:2,fields:['title'],finishedAt:'2026-11-30T13:00:00Z'}
const lookup={selected:false,sources:[],supplements:[],finishedAt:'2026-11-30T13:02:00Z'}
const archiveDone={originalTransfer:{status:'COMPLETED',updatedAt:'2026-11-30T13:03:00Z'},
  localIndex:{status:'COMPLETED',updatedAt:'2026-11-30T13:04:00Z'},
  workMetadata:{status:'COMPLETED',updatedAt:'2026-11-30T13:05:00Z'}}

test('waiting for dispatch is its own state, not a guess of progress',()=>{
  const p=taskProgress(base(null,'QUEUED'))
  assert.equal(p.activityKey,'progress.waitingDispatch')
  assert.equal(p.needsUser,false)
  assert.equal(p.hasRecordedStages,false)
})

test('scanning pages uses recorded page counts only, and shows the number',()=>{
  const p=taskProgress(base({current:'INFORMATION',startedAt:'2026-11-30T13:00:00Z',
    readingProgress:{stage:'OCR',completedPages:148,totalPages:327}}))
  assert.equal(p.activityKey,'progress.scanningPages')
  assert.deepEqual(p.pages,{completed:148,total:327})
})

test('reading without page data does not invent a page count',()=>{
  const p=taskProgress(base({current:'INFORMATION',startedAt:'2026-11-30T13:00:00Z'}))
  assert.equal(p.activityKey,'progress.reading')
  assert.equal(p.pages,null)
})

test('page counts are clamped and non-OCR stages are ignored',()=>{
  assert.deepEqual(taskProgress(base({readingProgress:{stage:'OCR',completedPages:999,totalPages:10}})).pages,{completed:10,total:10})
  assert.equal(taskProgress(base({readingProgress:{stage:'OTHER',completedPages:1,totalPages:10}})).pages,null)
  assert.equal(taskProgress(base({readingProgress:{stage:'OCR',completedPages:1,totalPages:0}})).pages,null)
})

test('needing a decision and having queued after a decision are different states',()=>{
  const waiting=taskProgress(base({current:'METADATA',information:info,waiting:{kind:'SOURCE'}},'PENDING_ARBITRATION'))
  assert.equal(waiting.activityKey,'progress.needsDecision')
  assert.equal(waiting.needsUser,true)
  assert.equal(waiting.resumeQueued,false)

  const queued=taskProgress(base({current:'METADATA',information:info},'PENDING_ARBITRATION',{resumeQueued:true}))
  assert.equal(queued.activityKey,'progress.resumeQueuedShort')
  assert.equal(queued.needsUser,false,'已排队的续跑不需要用户再操作')
  assert.equal(queued.resumeQueued,true)
})

test('a failed task asks for attention unless its resume is already queued',()=>{
  const failed=taskProgress(base({current:'PUBLICATION',information:info,
    archiveStages:{workMetadata:{status:'FAILED',error:'x'}}},'FAILED'))
  assert.equal(failed.activityKey,'progress.stopped')
  assert.equal(failed.needsUser,true)
  assert.deepEqual(failed.archiveFocus,{key:'workMetadata',status:'FAILED'})

  const queued=taskProgress(base({current:'PUBLICATION',information:info},'FAILED',{resumeQueued:true}))
  assert.equal(queued.needsUser,false)
})

test('archive focus names the step being done, not the last one finished',()=>{
  const index=taskProgress(base({current:'PUBLICATION',information:info,metadata:lookup,content:{versionId:'v',chapters:2},
    archiveStages:{originalTransfer:{status:'COMPLETED',updatedAt:'2026-11-30T13:03:00Z'}}}))
  assert.equal(index.activityKey,'progress.indexing')
  assert.equal(index.steps.find(s=>s.key==='ARCHIVE').state,'active')

  const writeback=taskProgress(base({current:'PUBLICATION',information:info,metadata:lookup,content:{versionId:'v',chapters:2},
    archiveStages:{originalTransfer:{status:'COMPLETED',updatedAt:'2026-11-30T13:03:00Z'},
      localIndex:{status:'COMPLETED',updatedAt:'2026-11-30T13:04:00Z'}}}))
  assert.equal(writeback.activityKey,'progress.writingBack')

  const transfer=taskProgress(base({current:'PUBLICATION',information:info,metadata:lookup,content:{versionId:'v',chapters:2}}))
  assert.equal(transfer.activityKey,'progress.publishing','尚无任何归档记录时不宣称正在传输原件')
})

test('stage elapsed time comes only from that stage’s own timestamps',()=>{
  const p=taskProgress(base({current:'PUBLICATION',startedAt:'2026-11-30T12:46:23Z',status:'WARN',
    information:{...info,finishedAt:'2026-11-30T13:00:00Z'},metadata:lookup,content:{versionId:'v',chapters:2},
    archiveStages:archiveDone},'WARN'))
  const read=p.steps.find(s=>s.key==='READ')
  assert.equal(read.elapsedSeconds,817,'读取阶段用 info.finishedAt - startedAt')
  const lookupStep=p.steps.find(s=>s.key==='LOOKUP')
  assert.equal(lookupStep.elapsedSeconds,120)
  // 正文保存没有自己的完成时间字段：不给耗时，也不拿别的阶段时间冒充
  assert.equal(p.steps.find(s=>s.key==='SAVE').elapsedSeconds,null)
  assert.equal(p.steps.find(s=>s.key==='SAVE').finishedAt,null)
})

test('no percentage is produced anywhere',()=>{
  const p=taskProgress(base({current:'INFORMATION',startedAt:'2026-11-30T13:00:00Z',
    readingProgress:{stage:'OCR',completedPages:1,totalPages:3}}))
  assert.equal(Object.keys(p).includes('percent'),false)
  assert.equal(JSON.stringify(p).includes('percent'),false)
})

test('stage elapsed formats minutes and seconds, and rejects missing values',()=>{
  assert.equal(stageElapsedText(817),'13 分 37 秒')
  assert.equal(stageElapsedText(60),'1 分')
  assert.equal(stageElapsedText(46),'46 秒')
  assert.equal(stageElapsedText(null),'')
  assert.equal(stageElapsedText(-1),'')
})

test('historical tasks without any recorded stage do not show four empty steps',()=>{
  const p=taskProgress(base(null,'SUCCESS'))
  assert.equal(p.hasRecordedStages,false)
  assert.equal(p.activityKey,'progress.finished')
})

test('page progress keeps the read stage in progress even if an older read record exists',()=>{
  // 重跑/续读时旧记录里可能已有 information；只要后端还在报页数，就不能显示「读取已完成」。
  const p=taskProgress(base({current:'INFORMATION',startedAt:'2026-11-30T13:00:00Z',
    information:{...info,finishedAt:'2026-11-30T12:00:00Z'},
    readingProgress:{stage:'OCR',completedPages:40,totalPages:327}}))
  assert.equal(p.steps.find(s=>s.key==='READ').state,'active')
  assert.deepEqual(p.pages,{completed:40,total:327})
})
