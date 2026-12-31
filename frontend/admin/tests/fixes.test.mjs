/**
 * P0/P1 管理端前端缺陷修复回归测试（node:test，无 DOM 依赖，源码契约 + 逻辑抽取求值）
 *
 * 覆盖（对应 design-spec 模块 3）：
 *   P0-1  Admin 编辑已发布（PUBLISHED）文章主按钮仅更新，绝不再调用 /publish
 *   P1-16 举报管理（Reports.vue）、看板（Dashboard.vue）与处置弹窗（ReportHandleDialog.vue）
 *         全面适配 targetType=MESSAGE（统一映射 / 下拉筛选 / MESSAGE 仅 DISMISS、BAN_USER、NONE）
 *   P1-17 文章管理（Articles.vue）为 PENDING_REVIEW 补驳回/违规下架入口并收紧 canApprove
 *   P1-19 Admin 编辑器监听 route.params.id：切新建态完整重置，切不同文章 id 重载
 *
 * 运行：node --test frontend/admin/tests/fixes.test.mjs
 */
import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { fileURLToPath, pathToFileURL } from 'node:url'
import path from 'node:path'

import { targetTypeText, targetTypeTag, TARGET_TYPE_TEXT } from '../src/utils/targetType.js'

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const read = (rel) => readFileSync(path.join(ROOT, rel), 'utf8').replace(/\r/g, '')

const editor = read('src/views/ArticleEditor.vue')
const editorScript = editor.slice(editor.indexOf('<script setup>'), editor.indexOf('</script>'))
const editorTemplate = editor.slice(editor.indexOf('<template>'))
const reports = read('src/views/Reports.vue')
const reportsTemplate = reports.slice(reports.indexOf('<template>'))
const dashboard = read('src/views/Dashboard.vue')
const dashboardTemplate = dashboard.slice(dashboard.indexOf('<template>'))
const dialog = read('src/components/ReportHandleDialog.vue')
const dialogScript = dialog.slice(dialog.indexOf('<script setup>'), dialog.indexOf('</script>'))
const articles = read('src/views/Articles.vue')
const articlesTemplate = articles.slice(articles.indexOf('<template>'))

/** 提取以 signature 开头的函数体（花括号配平），找不到即断言失败 */
function fnBody(src, signature, label) {
  const idx = src.indexOf(signature)
  assert.ok(idx >= 0, `应能找到 ${label || signature}`)
  const open = src.indexOf('{', idx)
  let depth = 0
  for (let i = open; i < src.length; i++) {
    if (src[i] === '{') depth++
    else if (src[i] === '}') {
      depth--
      if (depth === 0) return src.slice(open + 1, i)
    }
  }
  assert.ok(false, `${label || signature} 花括号块不闭合`)
}

/** 从 start 处的 '{' 开始做花括号配平，返回块内文本 */
function blockFrom(src, start) {
  let depth = 0
  for (let i = start; i < src.length; i++) {
    if (src[i] === '{') depth++
    else if (src[i] === '}') {
      depth--
      if (depth === 0) return src.slice(start + 1, i)
    }
  }
  assert.ok(false, '花括号块不闭合')
}

describe('P1-16 统一 targetType 映射工具（utils/targetType.js）', () => {
  it('映射表覆盖 ARTICLE / COMMENT / MESSAGE 三类', () => {
    assert.deepEqual(Object.keys(TARGET_TYPE_TEXT).sort(), ['ARTICLE', 'COMMENT', 'MESSAGE'])
  })

  it('targetTypeText：ARTICLE→文章、COMMENT→评论、MESSAGE→私信，未知回显原文', () => {
    assert.equal(targetTypeText('ARTICLE'), '文章')
    assert.equal(targetTypeText('COMMENT'), '评论')
    assert.equal(targetTypeText('MESSAGE'), '私信')
    assert.equal(targetTypeText('OTHER'), 'OTHER')
    assert.equal(targetTypeText(undefined), '-')
  })

  it('targetTypeTag：MESSAGE 有独立标签色，未知类型回退 info', () => {
    assert.equal(targetTypeTag('MESSAGE'), 'danger')
    assert.ok(['primary', 'warning'].includes(targetTypeTag('ARTICLE')))
    assert.equal(targetTypeTag('UNKNOWN'), 'info')
  })
})

describe('P1-16 举报管理 / 看板 / 处置弹窗适配 MESSAGE', () => {
  it('Reports.vue 下拉筛选项补充「私信举报 (MESSAGE)」', () => {
    assert.match(reportsTemplate, /<el-option label="私信举报" value="MESSAGE" \/>/)
    assert.match(reportsTemplate, /<el-option label="文章举报" value="ARTICLE" \/>/)
    assert.match(reportsTemplate, /<el-option label="评论举报" value="COMMENT" \/>/)
  })

  it('Reports.vue 表格目标类型经统一映射渲染', () => {
    assert.match(reportsTemplate, /:type="targetTypeTag\(row\.targetType\)"/)
    assert.match(reportsTemplate, /\{\{ targetTypeText\(row\.targetType\) \}\}/)
    assert.match(reports, /import \{ targetTypeText, targetTypeTag \} from '@\/utils\/targetType'/)
    assert.ok(!reportsTemplate.includes("r.targetType === 'ARTICLE' ? '文章'"), '不得再散落三元判断')
  })

  it('Dashboard.vue 待处理举报列表经统一映射渲染', () => {
    assert.match(dashboardTemplate, /:type="targetTypeTag\(r\.targetType\)"/)
    assert.match(dashboardTemplate, /\{\{ targetTypeText\(r\.targetType\) \}\}/)
    assert.match(dashboard, /import \{ targetTypeText, targetTypeTag \} from '@\/utils\/targetType'/)
    assert.ok(!dashboardTemplate.includes("? '文章' : '评论'"), '看板不得再散落三元判断')
  })

  it('ReportHandleDialog.vue：MESSAGE 时仅提供 DISMISS / BAN_USER / NONE', () => {
    const options = fnBody(dialogScript, 'const actionOptions = computed', 'actionOptions')
    const msgAt = options.indexOf("type === 'MESSAGE'")
    assert.ok(msgAt >= 0, 'actionOptions 应有 MESSAGE 专属分支')
    const msgBranch = blockFrom(options, options.indexOf('{', options.indexOf('if (type', msgAt)))
    const values = [...msgBranch.matchAll(/value: '([A-Z_]+)'/g)].map((m) => m[1])
    assert.deepEqual(values, ['DISMISS', 'BAN_USER', 'NONE'], 'MESSAGE 动作必须恰好为 DISMISS/BAN_USER/NONE')
    for (const banned of ['HIDE_COMMENT', 'HIDE_AND_BAN', 'TAKEDOWN_ARTICLE', 'TAKEDOWN_AND_BAN']) {
      assert.ok(!msgBranch.includes(`'${banned}'`), `MESSAGE 分支不得出现 ${banned}`)
    }
  })

  it('ReportHandleDialog.vue：ARTICLE/COMMENT 分支与类型标签仍走统一映射', () => {
    const options = fnBody(dialogScript, 'const actionOptions = computed', 'actionOptions')
    assert.match(options, /const isArticle = type === 'ARTICLE'/, '保留文章/评论分支')
    assert.match(dialog, /:type="targetTypeTag\(report\.targetType\)"/)
    assert.match(dialog, /\{\{ targetTypeText\(report\.targetType\) \}\}/)
    assert.match(dialogScript, /import \{ targetTypeText, targetTypeTag \} from '@\/utils\/targetType'/)
  })
})

describe('P0-1 Admin：编辑已发布文章主按钮仅更新，不误调 /publish', () => {
  it('主按钮文案由 saveBtnText 驱动：PUBLISHED 为「保存更新」', () => {
    const expr = editorScript.match(/const canPublish = computed\(\(\) => (.*)\)/)[1]
    const label = editorScript.match(/const saveBtnText = computed\(\(\) => (.*)\)/)[1]
    for (const value of ['DRAFT', 'OFFLINE', 'PUBLISHED', 'PENDING_REVIEW', 'TAKEDOWN']) {
      const allowed = Function('status', 'return ' + expr)({ value })
      assert.equal(allowed, ['DRAFT', 'OFFLINE'].includes(value))
      assert.equal(Function('canPublish', 'return ' + label)({ value: allowed }), allowed ? '保存并发布' : '保存更新')
    }
    assert.match(editorScript, /saveAndPublish && savedId && canPublish\.value/)
    assert.match(editorTemplate, /<el-icon><Promotion \/><\/el-icon>&nbsp;\{\{ saveBtnText \}\}/, '主按钮绑定 saveBtnText')
  })

  it('save() 的 PUBLISHED 分支仅保存更新并提示「更新成功」，绝不调用 publishArticle', () => {
    const save = fnBody(editorScript, 'async function save(saveAndPublish)', 'save')
    const checkAt = save.indexOf("status.value === 'PUBLISHED'")
    assert.ok(checkAt >= 0, 'save 应有 PUBLISHED 专属分支')
    const branch = blockFrom(save, save.indexOf('{', checkAt))
    assert.match(branch, /ElMessage\.success\('更新成功'\)/)
    assert.ok(!branch.includes('publishArticle'), 'PUBLISHED 分支绝不调用 publishArticle')
    assert.ok(checkAt < save.indexOf('publishArticle('), 'PUBLISHED 短路分支必须先于发布调用')
    // 非发布态保留保存后发布的原有链路
    assert.match(save, /await publishArticle\(savedId\)/)
    assert.match(save, /ElMessage\.success\('发布成功'\)/)
  })
})

describe('P1-17 Admin：PENDING_REVIEW 驳回入口 + canApprove 收紧', () => {
  const canApproveBody = fnBody(articles, 'function canApprove(row)', 'canApprove')
  const canApproveOf = new Function('row', canApproveBody)

  it('canApprove 收紧为 PENDING_REVIEW 或（PUBLISHED 且 reviewStatus !== APPROVED）', () => {
    assert.match(canApproveBody, /row\.status === 'PENDING_REVIEW'/)
    assert.match(canApproveBody, /row\.status === 'PUBLISHED' && row\.reviewStatus !== 'APPROVED'/)
  })

  it('行为矩阵：已合规发布文不再可审，待巡检/被驳回发布文与申诉文可审', () => {
    assert.equal(canApproveOf({ status: 'PENDING_REVIEW', reviewStatus: 'UNREVIEWED' }), true, '申诉待复审可审')
    assert.equal(canApproveOf({ status: 'PUBLISHED', reviewStatus: 'UNREVIEWED' }), true, '已发布待巡检可审')
    assert.equal(canApproveOf({ status: 'PUBLISHED', reviewStatus: 'REJECTED' }), true, '已发布被驳回可复审')
    assert.equal(canApproveOf({ status: 'PUBLISHED', reviewStatus: 'APPROVED' }), false, '已合规发布文不可重复审')
    assert.equal(canApproveOf({ status: 'DRAFT', reviewStatus: 'UNREVIEWED' }), false, '草稿不可审')
    assert.equal(canApproveOf({ status: 'OFFLINE', reviewStatus: 'APPROVED' }), false, '下架且合规不可审')
    assert.equal(canApproveOf({ status: 'TAKEDOWN', reviewStatus: 'UNREVIEWED' }), false, '违规下架不可审')
  })

  it('违规下架入口扩展到 PENDING_REVIEW，并对申诉文显示「驳回申诉」', () => {
    assert.match(
      articlesTemplate,
      /v-if="\['PUBLISHED', 'OFFLINE', 'PENDING_REVIEW'\]\.includes\(row\.status\)"/,
      '下架/驳回入口条件应包含 PENDING_REVIEW'
    )
    assert.match(articlesTemplate, /\{\{ row\.status === 'PENDING_REVIEW' \? '驳回申诉' : '违规下架' \}\}/)
  })
})

describe('P1-19 Admin：编辑器路由复用重置与重载', () => {
  it('resetEditor 完整重置表单 / 状态 / loadedId', () => {
    const reset = fnBody(editor, 'function resetEditor()', 'resetEditor')
    for (const field of ['form.title', 'form.summary', 'form.categoryId', 'form.tags', 'form.coverUrl', 'form.content']) {
      assert.ok(new RegExp(`${field.replace('.', '\\.')} = `).test(reset), `resetEditor 应重置 ${field}`)
    }
    assert.match(reset, /status\.value = 'DRAFT'/)
    assert.match(reset, /loadedId\.value = null/)
  })

  it('watch route.params.id：切不同文章 id 重载，切新建态（无 id）触发完整重置', () => {
    assert.match(editorScript, /watch\(\s*\(\) => route\.params\.id,/)
    const watchBody = fnBody(editorScript, 'watch(\n  () => route.params.id,', 'route.params.id watch')
    assert.match(watchBody, /if \(articleId\.value !== loadedId\.value\) loadArticle\(\)/, '不同文章 id 应重载')
    assert.match(watchBody, /resetEditor\(\)/, '无 id 新建态应完整重置')
  })

  it('新建落地后先记 loadedId 再 replace，防止 watch 对新地址重复加载', () => {
    const save = fnBody(editor, 'async function save(saveAndPublish)', 'save')
    const markAt = save.indexOf('loadedId.value = savedId')
    const replaceAt = save.indexOf('router.replace(`/articles/${savedId}/edit`)')
    assert.ok(markAt >= 0 && replaceAt > markAt, '应先置 loadedId 再 replace 路由')
  })
})
