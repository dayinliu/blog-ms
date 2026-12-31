/**
 * P0/P1 前端缺陷修复回归测试（node:test，无 DOM 依赖，源码契约 + 逻辑抽取求值）
 *
 * 覆盖（对应 design-spec 模块 3）：
 *   P0-1  编辑已发布（PUBLISHED）文章主按钮仅更新，绝不再调用 /publish
 *   P1-5  非 PUBLISHED 文章详情页禁用/隐藏点赞、收藏、举报与发表评论入口并给出状态提示
 *   P1-18 编辑器 tags 纳入脏检查/保存、在途保存串行化防并发重复建稿、TAKEDOWN 申诉前先落库
 *   P1-19 编辑器监听 route.params.id：切新建态完整重置，切不同文章 id 重载
 *   P1-20 Me.vue 清空头像直接传空串 ""
 *
 * 运行：node --test frontend/portal/tests/fixes.test.mjs
 */
import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import path from 'node:path'

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const read = (rel) => readFileSync(path.join(ROOT, rel), 'utf8').replace(/\r/g, '')

const editor = read('src/views/creator/ArticleEditor.vue')
const editorScript = editor.slice(editor.indexOf('<script setup>'), editor.indexOf('</script>'))
const editorTemplate = editor.slice(editor.indexOf('<template>'))
const detail = read('src/views/ArticleDetail.vue')
const detailScript = detail.slice(detail.indexOf('<script setup>'), detail.indexOf('</script>'))
const detailTemplate = detail.slice(detail.indexOf('<template>'))
const meVue = read('src/views/Me.vue')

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

describe('P0-1 Portal：编辑已发布文章主按钮仅更新，不误调 /publish', () => {
  const btnBody = editorScript.match(/const publishBtnText = computed\(\(\) => \{([\s\S]*?)\n\}\)/)?.[1]
  assert.ok(btnBody, '应能提取 publishBtnText computed')
  const btnTextOf = new Function('articleStatus', btnBody)

  it('PUBLISHED 状态主按钮文案为「保存更新」，非发布态仍为「立即发布」', () => {
    assert.equal(btnTextOf({ value: 'PUBLISHED' }), '保存更新')
    assert.equal(btnTextOf({ value: 'DRAFT' }), '立即发布')
    assert.equal(btnTextOf({ value: 'OFFLINE' }), '重新发布')
  })

  it('onPublish 的 PUBLISHED 分支仅调用 updateArticle 并提示「更新成功」', () => {
    const pub = fnBody(editorScript, 'async function onPublish()', 'onPublish')
    const checkAt = pub.indexOf("articleStatus.value === 'PUBLISHED'")
    assert.ok(checkAt >= 0, 'onPublish 应有 PUBLISHED 专属分支')
    const branch = blockFrom(pub, pub.indexOf('{', checkAt))
    assert.match(branch, /await updateArticle\(currentLoadedId\.value, payload\(\)\)/, 'PUBLISHED 分支应完整更新')
    assert.match(branch, /ElMessage\.success\('更新成功'\)/, 'PUBLISHED 分支应提示更新成功')
    assert.ok(!/publishArticle/.test(branch), 'PUBLISHED 分支绝不调用 publishArticle')
  })

  it('非 PUBLISHED 分支保留先落库再发布的原有链路', () => {
    const pub = fnBody(editorScript, 'async function onPublish()', 'onPublish')
    assert.match(pub, /await publishArticle\(currentLoadedId\.value\)/)
    assert.match(pub, /ElMessage\.success\('发布成功'\)/)
    const checkAt = pub.indexOf("articleStatus.value === 'PUBLISHED'")
    const publishAt = pub.indexOf('publishArticle(')
    assert.ok(checkAt < publishAt, 'PUBLISHED 短路分支必须先于发布调用')
  })

  it('PUBLISHED 状态下手动保存与发布均先等在途保存完成', () => {
    const pub = fnBody(editorScript, 'async function onPublish()', 'onPublish')
    const branch = blockFrom(pub, pub.indexOf('{', pub.indexOf("articleStatus.value === 'PUBLISHED'")))
    assert.match(branch, /await waitPendingAutosave\(\)/)
    const manual = fnBody(editorScript, 'async function manualSave()', 'manualSave')
    assert.match(manual, /await waitPendingAutosave\(\)/)
  })
})

describe('P1-5 Portal：非 PUBLISHED 文章详情页关闭互动与评论写入', () => {
  it('存在 isPublished computed（仅 PUBLISHED 为真）', () => {
    assert.match(
      detailScript,
      /const isPublished = computed\(\(\) => article\.value\?\.status === 'PUBLISHED'\)/
    )
  })

  it('互动条点赞/收藏/举报按钮以 v-if="isPublished" 隐藏（查看评论保留）', () => {
    assert.match(detailTemplate, /v-if="isPublished"\s+class="action-bar__btn"\s+:class="\{ 'is-liked': liked \}"/, '点赞按钮应隐藏')
    assert.match(detailTemplate, /v-if="isPublished"\s+class="action-bar__btn"\s+:class="\{ 'is-favorited': favorited \}"/, '收藏按钮应隐藏')
    assert.match(detailTemplate, /v-if="isPublished" class="action-bar__btn" title="举报"/, '举报按钮应隐藏')
    assert.match(detailTemplate, /title="查看评论"/, '查看评论跳转保留')
  })

  it('评论写入入口：非 PUBLISHED 时以关闭提示替代登录引导之外的评论框', () => {
    assert.match(detailTemplate, /v-else-if="!isPublished" class="comment-closed-hint"/, '非发布态展示关闭提示')
    assert.match(detailTemplate, /<div v-else class="comment-editor">/, '发布态才渲染评论框')
    assert.match(detailTemplate, /\{\{ interactionClosedHint \}\}/, '关闭提示绑定状态文案')
  })

  it('状态提示文案覆盖 DRAFT / OFFLINE / TAKEDOWN / PENDING_REVIEW', () => {
    const hint = fnBody(detailScript, 'const interactionClosedHint = computed', 'interactionClosedHint')
    for (const s of ['DRAFT', 'OFFLINE', 'TAKEDOWN', 'PENDING_REVIEW']) {
      assert.ok(new RegExp(`${s}:`).test(hint), `提示文案应覆盖 ${s}`)
    }
  })

  it('点赞/收藏/举报/回复/发评论五个入口全部前置 guardInteraction 守卫', () => {
    for (const fn of ['toggleLike', 'toggleFavorite', 'openReport', 'startReply', 'submitComment']) {
      const body = fnBody(detailScript, `function ${fn}(`, fn).trim()
      assert.ok(body.startsWith('if (!guardInteraction()) return'), `${fn} 必须先经 guardInteraction 拦截`)
    }
    assert.match(detailScript, /function guardInteraction\(\) \{[\s\S]*?if \(isPublished\.value\) return true/)
  })
})

describe('P1-18 Portal：tags 脏检查与保存 + 防并发建稿 + TAKEDOWN 申诉前落库', () => {
  it('form.tags 纳入 snapshotBaseline 与 isDirty 基线数组', () => {
    const baseline = fnBody(editorScript, 'function snapshotBaseline()', 'snapshotBaseline')
    const dirty = fnBody(editorScript, 'function isDirty()', 'isDirty')
    const tagsArr = 'form.title, form.content, form.summary, form.coverUrl, form.categoryId, form.tags'
    assert.ok(baseline.includes(tagsArr), 'snapshotBaseline 应包含 form.tags')
    assert.ok(dirty.includes(tagsArr), 'isDirty 应包含 form.tags')
  })

  it('自动保存 watch 源数组包含 form.tags', () => {
    assert.match(
      editorScript,
      /\(\) => \[form\.title, form\.content, form\.summary, form\.coverUrl, form\.categoryId, form\.tags\],/
    )
  })

  it('保存响应只确认请求时的版本，期间输入的内容必须重新排队', () => {
    const form = { title: 'first', tags: [] }
    const code = editorScript.slice(editorScript.indexOf('function captureSave('), editorScript.indexOf('async function doAutosave('))
    const run = Function('form', `
      let editorEpoch = 1, baseline, queued = 0, saved = 0
      const autosaveState = {}
      function isDirty() { ${fnBody(editorScript, 'function isDirty()')} }
      function scheduleAutosave() { queued++ }
      function touchSavedNow() { saved++ }
      ${code}
      const complete = captureSave()
      form.title = 'second'
      complete()
      const pending = [queued, saved, isDirty()]
      captureSave()()
      return [pending, [queued, saved, isDirty()]]
    `)
    assert.deepEqual(run(form), [[1, 0, true], [1, 1, false]])
  })

  it('manualSave 已有稿件时走完整 updateArticle(id, payload())（含 tags）', () => {
    const manual = fnBody(editorScript, 'async function manualSave()', 'manualSave')
    assert.match(manual, /await updateArticle\(currentLoadedId\.value, payload\(\)\)/)
    assert.match(manual, /await waitPendingAutosave\(\)/, 'manualSave 前应等待在途保存')
  })

  it('在途保存经 autosavePromise 串行化：同一时刻至多一个建稿/保存请求', () => {
    assert.match(editorScript, /let autosavePromise = null/)
    const run = fnBody(editorScript, 'function runAutosave()', 'runAutosave')
    assert.match(run, /if \(!autosavePromise\) \{/, 'runAutosave 应复用在途 Promise')
    assert.match(editorScript, /debounceTimer = setTimeout\(\(\) => \{\s*runAutosave\(\)/, '防抖定时器经 runAutosave 串行')
    const pub = fnBody(editorScript, 'async function onPublish()', 'onPublish')
    const appeal = fnBody(editorScript, 'async function onAppeal()', 'onAppeal')
    assert.match(pub, /await waitPendingAutosave\(\)/, 'onPublish 前应等待在途保存')
    assert.match(appeal, /await waitPendingAutosave\(\)/, 'onAppeal 前应等待在途保存')
  })

  it('TAKEDOWN 态保留保存按钮（文案「保存修改」），onAppeal 先校验并落库再申诉', () => {
    assert.match(editorTemplate, /articleStatus === 'TAKEDOWN' \? '保存修改' : '保存草稿'/)
    assert.match(editorTemplate, /@click="manualSave"/, '保存按钮始终存在（含 TAKEDOWN 态）')
    const appeal = fnBody(editorScript, 'async function onAppeal()', 'onAppeal')
    assert.match(appeal, /if \(!form\.title\.trim\(\) \|\| !form\.content\.trim\(\)\)/, '申诉前校验标题正文')
    const updateAt = appeal.indexOf('await updateArticle(')
    const appealAt = appeal.indexOf('await appealArticle(')
    assert.ok(updateAt >= 0 && appealAt > updateAt, '未保存改动必须先 updateArticle 落库，再调用 appealArticle')
    assert.match(appeal, /if \(isDirty\(\)\) \{[\s\S]*?await updateArticle\(currentLoadedId\.value, payload\(\)\)/)
  })
})

describe('P1-19 Portal：编辑器路由复用重置与重载', () => {
  it('resetEditor 完整重置表单 / id / 状态 / 定时器 / 基线', () => {
    const reset = fnBody(editorScript, 'function resetEditor()', 'resetEditor')
    assert.match(reset, /clearTimeout\(debounceTimer\)/, '重置应清掉防抖定时器')
    for (const field of ['form.title', 'form.content', 'form.summary', 'form.coverUrl', 'form.categoryId', 'form.tags']) {
      assert.ok(new RegExp(`${field.replace('.', '\\.')} = `).test(reset), `resetEditor 应重置 ${field}`)
    }
    assert.match(reset, /currentLoadedId\.value = null/)
    assert.match(reset, /createdLocally\.value = false/)
    assert.match(reset, /articleStatus\.value = 'DRAFT'/)
    assert.match(reset, /takedownReason\.value = ''/)
    assert.match(reset, /snapshotBaseline\(\)/, '重置后应重建基线防误判脏')
  })

  it('watch route.params.id：切不同文章 id 重载，切新建态（无 id）触发完整重置', () => {
    assert.match(editorScript, /watch\(\s*\(\) => route\.params\.id,/)
    const watchBody = fnBody(editorScript, 'watch(\n  () => route.params.id,', 'route.params.id watch')
    assert.match(watchBody, /if \(currentLoadedId\.value !== n\) loadArticle\(n\)/, '不同文章 id 应重载')
    assert.match(watchBody, /resetEditor\(\)/, '无 id 新建态应完整重置')
  })
})

describe('P1-20 Portal：Me.vue 清空头像传空串而非 undefined', () => {
  it('avatarUrl 直接传 trim() 后的值（空串可清空头像）', () => {
    assert.match(meVue, /avatarUrl: profileForm\.avatarUrl\.trim\(\),/, '应直接传 trim 结果（空串 ""）')
    assert.ok(
      !meVue.includes('avatarUrl: profileForm.avatarUrl.trim() || undefined'),
      '不得再回退为 undefined（undefined 会被后端忽略导致头像无法清空）'
    )
  })
})
