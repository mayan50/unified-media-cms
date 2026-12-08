import { readFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { test } from 'node:test'
import assert from 'node:assert/strict'
import { createI18n } from 'vue-i18n'

// 只渲染/计算真实模块，不跑浏览器、不连后端：验证提醒口径与失败环节，不承担视觉验收。
const require = createRequire(import.meta.url)
const ts = require('typescript')
function loadTs(source) {
  const code = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 } }).outputText
  const module = { exports: {} }
  new Function('require', 'module', 'exports', code)((id) => require(id), module, module.exports)
  return module.exports
}
const utils = loadTs(readFileSync(new URL('../src/utils/taskOutcomeNotices.ts', import.meta.url), 'utf8'))
const locales = Object.fromEntries(['zh', 'en'].map(locale => [locale,
  loadTs(readFileSync(new URL(`../src/locales/${locale}.ts`, import.meta.url), 'utf8')).default]))
function translator(locale) {
  const i18n = createI18n({ legacy: false, locale, missingWarn: false, fallbackWarn: false, messages: locales })
  return (key, params) => i18n.global.t(key, params ?? {})
}

const authorTask = {
  status: 'PENDING_ARBITRATION',
  organizationOutcome: { version: 1, current: 'METADATA', waiting: { kind: 'SOURCE', source: 'internet-metadata', candidates: 1, reason: 'AUTHOR_CONFLICT' } },
}
const unknownReasonTask = {
  status: 'PENDING_ARBITRATION',
  organizationOutcome: { version: 1, current: 'METADATA', waiting: { kind: 'SOURCE', source: 'internet-metadata', candidates: 1 } },
}
const multipleTask = {
  status: 'PENDING_ARBITRATION',
  organizationOutcome: { version: 1, current: 'METADATA', waiting: { kind: 'SOURCE', source: 'internet-metadata', candidates: 2 } },
}

test('zh: 单候选且后端给出作者原因时显示「作者待确认 · 1 条候选」', () => {
  const text = utils.pendingDecisionText(authorTask, translator('zh'))
  assert.equal(text, '作者待确认 · 1 条候选')
})

test('en: single author candidate keeps the same meaning', () => {
  const text = utils.pendingDecisionText(authorTask, translator('en'))
  assert.equal(text, 'Author needs confirmation · 1 candidate')
})

test('缺少原因字段时不猜作者，也不说多个候选', () => {
  const zh = utils.pendingDecisionText(unknownReasonTask, translator('zh'))
  const en = utils.pendingDecisionText(unknownReasonTask, translator('en'))
  assert.equal(zh, '资料待确认 · 1 条候选')
  assert.equal(en, 'Metadata needs confirmation · 1 candidate')
})

test('只有多条候选时才出现「多个候选」', () => {
  const zh = utils.pendingDecisionText(multipleTask, translator('zh'))
  assert.equal(zh, '多个候选（2 条）')
  assert.ok(!utils.pendingDecisionText(authorTask, translator('zh')).includes('多个候选'))
})

test('已裁决排队时不再提示旧一轮的多个候选', () => {
  const queued = { ...multipleTask, resumeQueued: true }
  assert.equal(utils.pendingDecisionText(queued, translator('zh')), null)
  assert.deepEqual(utils.outcomeNotices(queued, translator('zh')), [])
})

const lintTask = {
  status: 'WARN',
  organizationOutcome: {
    version: 1, current: 'PUBLICATION',
    covers: { available: 0, unreadable: 1, rejectedQuality: 0 },
    images: { 'text-cover': 'GENERATED' },
    metadata: { selected: false, sources: [
      { source: 'douban', name: '豆瓣图书', status: 'FOUND', fields: ['title', 'author'] },
      { source: 'fanqie', name: '番茄小说', status: 'ERROR', fields: [] },
    ] },
    information: { format: 'PDF', bytes: 67298637, chapters: 513, fields: ['title'], readWarnings: [
      'OCR文字已归一化：半角标点转全角537处、繁体转简体2处',
      '2页识别置信度偏低（第129、139页），该处文字可能有漏行或乱码，建议人工抽查',
      '4页未提取到文字（第5、177、325、327页），原页已保留；空白页与整页插图也计入此数',
    ] },
    content: { versionId: 'v1', chapters: 513 },
  },
}

test('三类警告分别成条，不合并成一句', () => {
  const notices = utils.outcomeNotices(lintTask, translator('zh'))
  const codes = notices.map(item => item.code)
  assert.ok(codes.includes('sourceError:fanqie'))
  assert.ok(codes.includes('coverUnreadable'))
  assert.ok(codes.includes('ocr'))
  assert.equal(notices.length, 3)
  assert.equal(notices.find(item => item.code === 'sourceError:fanqie').text, '番茄小说查询失败')
  assert.equal(notices.find(item => item.code === 'sourceError:fanqie').severity, 'info')
  assert.equal(notices.find(item => item.code === 'ocr').severity, 'warning')
})

test('空白页和归一化统计留在详情，只有正文识别问题进警告', () => {
  const outcome = {information: {readWarnings: [
    'OCR空白页：4页（第5、177、325、327页），原页已保留',
    'OCR文字已归一化：半角标点转全角537处',
  ]}, metadata: {sources: [{source:'douban', status:'ERROR'}]}}
  const notices = utils.outcomeNotices({status:'SUCCESS', organizationOutcome:outcome}, translator('zh'))
  assert.deepEqual(notices.map(({code,severity}) => [code,severity]), [['sourceError:douban','info']])
})

test('任务成功后仍保留可选补充与封面失败的具体提示', () => {
  const outcome = {
    covers: { available: 0, unreadable: 1, failures: { FORBIDDEN_TARGET: 1 } },
    images: { 'text-cover': 'GENERATED' },
    metadata: { details: { failed: 1 } },
  }
  const notices = utils.outcomeNotices({ status: 'SUCCESS', organizationOutcome: outcome }, translator('zh'))
  assert.deepEqual(notices.map(notice => notice.code), ['coverUnreadable', 'coverDestinationBlocked', 'internetSupplement'])
  assert.ok(notices.every(notice => notice.severity === 'info'))
  assert.ok(notices[1].text.includes('DNS'))
})

test('OCR 页码取自后端文案，不补造', () => {
  const pages = utils.readWarningPages(lintTask.organizationOutcome.information.readWarnings)
  assert.deepEqual(pages, [5, 129, 139, 177, 325, 327])
  assert.deepEqual(utils.readWarningPages(['OCR文字已归一化：半角标点转全角537处']), [])
})

// 真实样本《贤妻良妇》：WARN 但无来源/封面/OCR 问题，只有正文比较待复核。
const comparisonTask = {
  status: 'WARN',
  organizationOutcome: {
    version: 1, current: 'PUBLICATION', status: 'WARN',
    covers: { available: 0, unreadable: 0, rejectedQuality: 0 },
    images: { 'text-cover': 'GENERATED' },
    metadata: { selected: false, sources: [{ source: 'douban', name: '豆瓣图书', status: 'NOT_FOUND', fields: [] }] },
    information: { format: 'TXT', bytes: 1144860, chapters: 107, fields: ['author', 'title'], readWarnings: [] },
    content: { versionId: 'v2', chapters: 107 },
    textAnalysis: { fragments: 'NO_CONFIRMED_SET', comparison: 'REVIEW_REQUIRED' },
  },
}

test('正文比较待复核：WARN 任务列表不留空原因', () => {
  const notices = utils.outcomeNotices(comparisonTask, translator('zh'))
  assert.equal(notices.length, 1)
  assert.equal(notices[0].code, 'textComparison')
  assert.equal(notices[0].text, '正文比较待复核')
  assert.equal(utils.outcomeNotices(comparisonTask, translator('en'))[0].text, 'Text comparison needs review')
})

test('正文比较已完成时不再提示待复核', () => {
  const done = { status: 'WARN', organizationOutcome: { ...comparisonTask.organizationOutcome, textAnalysis: { comparison: 'COMPLETE' } } }
  assert.equal(utils.outcomeNotices(done, translator('zh')).length, 0)
})

const coverFallbackTask = {
  status: 'WARN',
  organizationOutcome: {
    version: 1, current: 'PUBLICATION',
    covers: { available: 0, unreadable: 1, rejectedQuality: 0 },
    images: { 'text-cover': 'KEPT_EXISTING' },
    metadata: { selected: false, sources: [{ source: 'jjwxc', name: '晋江文学城', status: 'FOUND', fields: ['title'] }] },
    information: { format: 'TXT', bytes: 2351042, chapters: 174, fields: ['title'], readWarnings: [] },
    content: { versionId: 'v2', chapters: 174 },
  },
}

test('封面候选读取失败但沿用现有封面时只给整句', () => {
  const notices = utils.outcomeNotices(coverFallbackTask, translator('zh'))
  assert.deepEqual(notices.map(item => item.code), ['coverFallback'])
  assert.equal(notices[0].text, '封面候选读取失败，已沿用现有封面')
  assert.equal(utils.hasCoverFallback(coverFallbackTask.organizationOutcome), true)
})

test('仍有可用候选时只报告读取失败的候选数量', () => {
  const outcome = { ...coverFallbackTask.organizationOutcome, covers: { available: 1, unreadable: 1 } }
  assert.equal(utils.hasCoverFallback(outcome), false)
  assert.equal(utils.outcomeNotices({ status: 'SUCCESS', organizationOutcome: outcome }, translator('zh'))[0].text, '封面候选不可读（1 张）')
})

test('失败环节按真实阶段区分：封面失败不得说成原件传输失败', () => {
  const coverFailure = {
    status: 'FAILED',
    organizationOutcome: {
      version: 1, current: 'PUBLICATION',
      publication: { saved: [], failed: 1, failures: [{ role: 'COVER', reason: '封面候选写入目标失败' }] },
      archiveStages: { originalTransfer: { status: 'FAILED', error: '原件传输失败：封面写入失败' } },
      images: { 'text-cover': 'FAILED' },
    },
  }
  const stage = utils.failureStage(coverFailure)
  assert.equal(stage.stage, 'coverPublish')
  assert.equal(stage.labelKey, 'taskNotices.stageCover')
  // 失败原因取封面角色自己的原因，不回落到写着“原件传输失败”的旧串。
  assert.equal(stage.detail, '封面候选写入目标失败')
  assert.equal(translator('zh')(stage.labelKey), '发布封面失败')
  assert.deepEqual(stage.completedKeys, [])
})

test('原件复制失败保留复制环节，并列出已完成步骤', () => {
  const originalFailure = {
    status: 'FAILED',
    organizationOutcome: {
      version: 1, current: 'PUBLICATION',
      information: { format: 'TXT', bytes: 4077006, chapters: 328, fields: ['title'], readWarnings: [] },
      metadata: { selected: false, sources: [], finishedAt: '2026-11-26T15:44:47Z' },
      content: { versionId: 'v3', chapters: 328 },
      images: { 'text-cover': 'KEPT_EXISTING' },
      publication: { saved: [], failed: 1, failures: [{ role: 'ORIGINAL_SOURCE', reason: '输出位置已有不同或无法确认归属的文件，已保留现有文件' }] },
      archiveStages: { originalTransfer: { status: 'FAILED', error: '「原始文件」发布落盘失败' } },
    },
  }
  const stage = utils.failureStage(originalFailure)
  assert.equal(stage.stage, 'originalTransfer')
  assert.equal(translator('zh')(stage.labelKey), '复制原件失败')
  assert.deepEqual(stage.completedKeys, ['taskNotices.stepRead', 'taskNotices.stepMetadata', 'taskNotices.stepBody', 'taskNotices.stepCover'])
})

test('非失败任务没有失败环节，避免正常任务被标成异常', () => {
  assert.equal(utils.failureStage(lintTask), null)
})

test('目标同名文件待确认返回明确提示，不误报为资料待确认', () => {
  const conflictTask = {
    status: 'PENDING_ARBITRATION',
    organizationOutcome: {
      version: 1,
      waiting: { kind: 'TARGET_CONFLICT' },
      targetConflictReview: { fileName: '三体.txt', decision: 'PENDING' },
    },
  }
  assert.equal(utils.pendingDecisionText(conflictTask, translator('zh')), '目标同名文件待确认')
  assert.equal(utils.pendingDecisionText(conflictTask, translator('en')), 'Target file conflict needs confirmation')
})

test('旧原件清理失败展示具体环节、原因与已完成步骤（含原件/索引/资料）', () => {
  const cleanupFail = {
    status: 'FAILED',
    organizationOutcome: {
      version: 1, current: 'PUBLICATION',
      information: { format: 'TXT', bytes: 1024, chapters: 2, fields: ['title'], readWarnings: [] },
      metadata: { selected: false, sources: [], finishedAt: '2026-11-29T10:00:00Z' },
      content: { versionId: 'v1', chapters: 2 },
      archiveStages: {
        originalTransfer: { status: 'COMPLETED' },
        localIndex: { status: 'COMPLETED' },
        workMetadata: { status: 'COMPLETED' },
        oldOriginalCleanup: { status: 'FAILED', error: '旧原件路径不可访问，请检查目录权限后重试' },
      },
    },
  }
  const stage = utils.failureStage(cleanupFail)
  assert.equal(stage.stage, 'oldOriginalCleanup')
  assert.equal(translator('zh')(stage.labelKey), '清理旧原件失败')
  assert.equal(stage.detail, '旧原件路径不可访问，请检查目录权限后重试')
  assert.deepEqual(stage.completedKeys, [
    'taskNotices.stepRead',
    'taskNotices.stepMetadata',
    'taskNotices.stepBody',
    'taskNotices.stepCopy',
    'taskNotices.stepIndex',
    'taskNotices.stepWrite',
  ])
})

test('旧原件按本次确认保留后生成明确提醒（WARN）', () => {
  const keptTask = {
    status: 'WARN',
    organizationOutcome: {
      version: 1, current: 'PUBLICATION', status: 'WARN',
      archiveStages: {
        originalTransfer: { status: 'COMPLETED' },
        localIndex: { status: 'COMPLETED' },
        workMetadata: { status: 'COMPLETED' },
        oldOriginalCleanup: { status: 'KEPT_OLD', error: '已按本次确认保留旧原件与原有登记' },
      },
      oldOriginalCleanupReview: {
        keepOldAvailable: true,
        decision: 'KEEP_OLD',
        items: [{ assetFileId: 'f1', storageNodeId: 'n1', remotePath: '/lib1/a.txt', reason: '内容指纹与登记不一致', kind: 'OBJECT_CHANGED', keepOldRecommended: true }],
      },
    },
  }
  const notices = utils.outcomeNotices(keptTask, translator('zh'))
  assert.deepEqual(notices.map(n => n.code), ['oldOriginalKept'])
  assert.equal(notices[0].severity, 'warning')
  assert.equal(notices[0].text, '已按本次确认保留旧原件与原有登记')
  assert.equal(utils.failureStage(keptTask), null)
})

test('通用 findings 契约：按 level 精确区分 WARN 与 INFO，与媒体类型解耦', () => {
  const withFindings = {
    status: 'WARN',
    organizationOutcome: {
      version: 1,
      findings: [
        { level: 'INFO', category: 'SOURCE', code: 'SOURCE_UNAVAILABLE:douban', stage: 'LOOKUP', summary: '豆瓣图书 · 访问受限，已跳过' },
        { level: 'WARN', category: 'METADATA', code: 'NO_METADATA_MATCH', stage: 'LOOKUP', summary: '未查到外部资料，已按本地信息入库' },
      ],
    },
  }
  const notices = utils.outcomeNotices(withFindings, translator('zh'))
  assert.equal(notices.length, 2)
  assert.equal(notices[0].severity, 'warning')
  assert.equal(notices[0].code, 'NO_METADATA_MATCH')
  assert.equal(notices[0].stage, 'LOOKUP')
  assert.equal(notices[1].severity, 'info')
  assert.equal(notices[1].code, 'SOURCE_UNAVAILABLE:douban')
})

test('历史无 findings 任务可识别未命中外部书源，避免落回空泛提示', () => {
  const unmatched = {
    metadata: {
      selected: false,
      sources: [
        { source: 'douban', status: 'ERROR' },
        { source: 'jjwxc', status: 'NOT_FOUND' },
      ],
    },
  }
  const matched = {
    metadata: {
      selected: false,
      sources: [
        { source: 'douban', status: 'ERROR' },
        { source: 'jjwxc', status: 'FOUND' },
      ],
    },
  }
  assert.equal(utils.hasLegacyNoMetadataMatch(unmatched), true)
  assert.equal(utils.hasLegacyNoMetadataMatch(matched), false)
})

test('中英文词条覆盖所有用到的键', () => {
  for (const locale of ['zh', 'en']) {
    const t = translator(locale)
    for (const key of [
      'taskNotices.reasonAuthor', 'taskNotices.reasonMultiple', 'taskNotices.reasonWithOneCandidate', 'taskNotices.reasonTargetConflict',
      'taskNotices.coverFallback', 'taskNotices.coverUnreadable', 'taskNotices.sourceError', 'taskNotices.ocrWarnings',
      'taskNotices.oldOriginalKept', 'taskNotices.oldOriginalKeepAction', 'taskNotices.oldOriginalRetryCleanup',
      'taskNotices.oldOriginalKeepScopeHint', 'taskNotices.oldOriginalTransientHint',
      'taskNotices.oldOriginalKeepDispatchFailed', 'taskNotices.oldOriginalKeepContinueAction', 'taskNotices.oldOriginalKeepSavedHint',
      'taskNotices.oldOriginalAffectedTitle', 'taskNotices.oldOriginalRetainedTitle',
      'taskNotices.stageCopy', 'taskNotices.stageCover', 'taskNotices.stageIndex', 'taskNotices.stageWrite',
      'taskNotices.stageOldOriginalCleanup', 'taskNotices.stageSourceCleanup',
      'taskNotices.stageReason', 'taskNotices.stageCompleted', 'taskNotices.stageNext',
      'taskNotices.stepRead', 'taskNotices.stepMetadata', 'taskNotices.stepCompare', 'taskNotices.stepBody',
      'taskNotices.stepCover', 'taskNotices.stepCopy', 'taskNotices.stepIndex', 'taskNotices.stepWrite',
      'taskNotices.ocrDetailTitle', 'taskNotices.ocrPages', 'taskNotices.savedBody', 'taskNotices.savedSource',
      'taskNotices.syncTitle', 'taskNotices.syncNoComparable', 'taskNotices.syncPending', 'taskNotices.syncOpen',
      'taskNotices.coverFallbackDone', 'taskNotices.moreNotices', 'taskNotices.textComparisonReview',
    ]) {
      assert.notEqual(t(key), key, `${locale} missing ${key}`)
    }
  }
})
