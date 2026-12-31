<script setup>
import { ref, reactive, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter, onBeforeRouteLeave } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { MdEditor } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import { getCategoryList, getTagList, getArticleDetail } from '@/api/article'
import { createArticle, autosaveArticle, updateArticle, publishArticle, withdrawArticle, appealArticle, deleteArticle } from '@/api/creator'
import { uploadImage } from '@/api/media'
import ImageUploader from '@/components/ImageUploader.vue'

const route = useRoute()
const router = useRouter()

const FALLBACK_TITLE = '无标题草稿'

const pageLoading = ref(false)
const loadFailed = ref(false)
const saving = ref(false)
const publishing = ref(false)
const appealing = ref(false)
const autosaveState = ref('idle') // idle | saving | saved | error
const lastSavedAt = ref('')
const currentLoadedId = ref(null)
/** 首次创建前不满足（标题+正文均非空）不建稿 */
const createdLocally = ref(false)

const form = reactive({
  title: '',
  content: '',
  summary: '',
  coverUrl: '',
  categoryId: null,
  tags: []
})

const articleStatus = ref('DRAFT')
const takedownReason = ref('')

const STATUS_MAP = {
  DRAFT: { text: '草稿', type: 'info' },
  PUBLISHED: { text: '已发布', type: 'success' },
  OFFLINE: { text: '已下架', type: 'warning' },
  TAKEDOWN: { text: '违规下架', type: 'danger' },
  PENDING_REVIEW: { text: '申诉待复审', type: 'warning' }
}

/* ---- 分类 / 标签 ---- */
const categories = ref([])
const existingTags = ref([])

async function loadMeta() {
  try {
    const [cats, tags] = await Promise.all([getCategoryList(), getTagList()])
    categories.value = cats || []
    existingTags.value = (tags || []).map((t) => t.name)
  } catch {
    /* 元数据失败不阻塞编辑 */
  }
}

/* ---- 加载已有文章 ---- */
let editorEpoch = 0
let baseline = ''
let debounceTimer = null
let autosavePromise = null

async function loadArticle(id) {
  resetEditor()
  const epoch = editorEpoch
  pageLoading.value = true
  loadFailed.value = false
  try {
    const detail = await getArticleDetail(id)
    if (epoch !== editorEpoch) return
    form.title = detail?.title || ''
    form.content = detail?.content || ''
    form.summary = detail?.summary || ''
    form.coverUrl = detail?.coverUrl || ''
    form.categoryId = detail?.categoryId ?? null
    form.tags = [...(detail?.tags || [])]
    articleStatus.value = detail?.status || 'DRAFT'
    takedownReason.value = detail?.takedownReason || ''
    currentLoadedId.value = id
    createdLocally.value = true // 已有稿件，自动保存可走 autosave
    snapshotBaseline()
  } catch {
    if (epoch === editorEpoch) loadFailed.value = true
  } finally {
    if (epoch === editorEpoch) pageLoading.value = false
  }
}

/** 切回新建态时完整重置表单 / id / 状态 / 基线与定时器（路由复用组件实例） */
function resetEditor() {
  editorEpoch++
  clearTimeout(debounceTimer)
  form.title = ''
  form.content = ''
  form.summary = ''
  form.coverUrl = ''
  form.categoryId = null
  form.tags = []
  currentLoadedId.value = null
  createdLocally.value = false
  articleStatus.value = 'DRAFT'
  takedownReason.value = ''
  autosaveState.value = 'idle'
  lastSavedAt.value = ''
  loadFailed.value = false
  pageLoading.value = false
  snapshotBaseline()
}

watch(
  () => route.params.id,
  (id) => {
    if (route.name !== 'article-editor' && route.name !== 'article-editor-new') return
    const n = Number(id)
    if (Number.isInteger(n) && n > 0) {
      // 切换到另一篇文章：重载目标文章
      if (currentLoadedId.value !== n) loadArticle(n)
    } else {
      // 编辑态切回新建态：完整重置，防止复用上一篇文章内容
      resetEditor()
    }
  },
  { immediate: true }
)

/* ---- 3 秒防抖自动保存 ---- */
function snapshotBaseline() {
  baseline = JSON.stringify([form.title, form.content, form.summary, form.coverUrl, form.categoryId, form.tags])
}

function isDirty() {
  return baseline !== JSON.stringify([form.title, form.content, form.summary, form.coverUrl, form.categoryId, form.tags])
}

function scheduleAutosave() {
  clearTimeout(debounceTimer)
  if (!isDirty() || pageLoading.value) return
  if (!saving.value) autosaveState.value = 'dirty'
  debounceTimer = setTimeout(() => {
    runAutosave()
  }, 3000)
}

watch(
  () => [form.title, form.content, form.summary, form.coverUrl, form.categoryId, form.tags],
  () => scheduleAutosave(),
  { deep: true }
)

/** 等待在途建稿/保存完成（失败静默，由后续动作自行决定重试） */
function waitPendingAutosave() {
  if (!autosavePromise) return Promise.resolve()
  return autosavePromise.catch(() => {})
}

/** 串行入口：同一时刻至多一个在途保存，避免并发重复建稿 */
function runAutosave() {
  if (!autosavePromise) {
    autosavePromise = doAutosave().finally(() => {
      autosavePromise = null
    })
  }
  return autosavePromise
}

function payload() {
  return {
    title: form.title.trim(),
    content: form.content,
    summary: form.summary.trim() || undefined,
    coverUrl: form.coverUrl || undefined,
    categoryId: form.categoryId || undefined,
    tags: form.tags.length ? form.tags : undefined
  }
}

/** 保存成功后的统一状态回写（时间戳 + saved 态） */
function touchSavedNow() {
  const now = new Date()
  const p = (n) => String(n).padStart(2, '0')
  lastSavedAt.value = `${p(now.getHours())}:${p(now.getMinutes())}:${p(now.getSeconds())}`
  autosaveState.value = 'saved'
}

function captureSave(sent = JSON.stringify([form.title, form.content, form.summary, form.coverUrl, form.categoryId, form.tags])) {
  const epoch = editorEpoch
  return () => {
    if (epoch !== editorEpoch) return false
    baseline = sent
    if (isDirty()) {
      autosaveState.value = 'dirty'
      scheduleAutosave()
      return false
    }
    touchSavedNow()
    return true
  }
}

async function doAutosave() {
  if (saving.value || publishing.value || appealing.value) {
    scheduleAutosave()
    return
  }
  const epoch = editorEpoch
  const sent = JSON.stringify([form.title, form.content, form.summary, form.coverUrl, form.categoryId, form.tags])
  const complete = captureSave(sent)
  saving.value = true
  autosaveState.value = 'saving'
  try {
    if (!currentLoadedId.value) {
      // 首次建稿：标题与正文均需非空（POST 契约校验 NotBlank）
      if (!form.title.trim() || !form.content.trim()) {
        autosaveState.value = 'idle'
        return
      }
      const detail = await createArticle(payload())
      if (epoch !== editorEpoch) return
      const newId = Number(detail?.id)
      currentLoadedId.value = newId
      createdLocally.value = true
      // 同步路由到编辑态；先记 id 再 replace 防止 watch 重复加载
      router.replace(`/creator/editor/${newId}`).catch(() => {})
    } else if (JSON.stringify(JSON.parse(baseline).slice(2)) !== JSON.stringify(JSON.parse(sent).slice(2))) {
      // 增量接口不支持标签和清空元数据，必须走完整更新。
      await updateArticle(currentLoadedId.value, payload())
    } else {
      await autosaveArticle(currentLoadedId.value, {
        title: form.title.trim() || undefined,
        content: form.content || undefined,
        summary: form.summary.trim() || undefined,
        coverUrl: form.coverUrl || undefined,
        categoryId: form.categoryId || undefined
      })
    }
    complete()
  } catch {
    if (epoch === editorEpoch) autosaveState.value = 'error'
  } finally {
    saving.value = false
  }
}

async function manualSave() {
  if ((saving.value && !autosavePromise) || publishing.value || appealing.value) return
  clearTimeout(debounceTimer)
  // 先等在途建稿/保存完成，避免并发重复创建文章
  await waitPendingAutosave()
  if (!currentLoadedId.value) {
    if (!form.title.trim() || !form.content.trim()) {
      ElMessage.warning('首次保存需要先填写标题与正文')
      return
    }
    await runAutosave()
    if (autosaveState.value === 'saved') ElMessage.success('已保存')
    return
  }
  if (!form.title.trim() || !form.content.trim()) {
    ElMessage.warning('标题与正文不能为空，无法保存')
    return
  }
  // 已有稿件：走完整 updateArticle（包含 tags 等全部字段）
  const complete = captureSave()
  saving.value = true
  autosaveState.value = 'saving'
  try {
    await updateArticle(currentLoadedId.value, payload())
    if (complete()) ElMessage.success('已保存')
  } catch {
    autosaveState.value = 'error'
  } finally {
    saving.value = false
  }
}

/* ---- 发布 / 下架 / 申诉 / 删除 ---- */
async function onPublish() {
  if ((saving.value && !autosavePromise) || publishing.value || appealing.value) return
  clearTimeout(debounceTimer)
  if (!form.title.trim()) {
    ElMessage.warning('发布前请填写标题')
    return
  }
  if (!form.content.trim()) {
    ElMessage.warning('发布前请填写正文')
    return
  }
  // 已发布文章：主按钮仅更新内容，绝不再调用 /publish（重复发布会 409）
  if (articleStatus.value === 'PUBLISHED') {
    if (!currentLoadedId.value) return
    await waitPendingAutosave()
    publishing.value = true
    const complete = captureSave()
    try {
      await updateArticle(currentLoadedId.value, payload())
      if (complete()) ElMessage.success('更新成功')
    } catch {
      /* 拦截器已提示 */
    } finally {
      publishing.value = false
    }
    return
  }
  publishing.value = true
  try {
    // 先等待在途建稿/保存完成，避免并发重复建稿
    await waitPendingAutosave()
    // 先把最新内容落库再发布
    const complete = captureSave()
    if (!currentLoadedId.value) {
      const detail = await createArticle(payload())
      currentLoadedId.value = Number(detail?.id)
      createdLocally.value = true
      router.replace(`/creator/editor/${currentLoadedId.value}`).catch(() => {})
    } else if (isDirty()) {
      await updateArticle(currentLoadedId.value, payload())
    }
    if (!complete()) return
    await publishArticle(currentLoadedId.value)
    articleStatus.value = 'PUBLISHED'
    ElMessage.success('发布成功')
  } catch {
    /* 拦截器已提示 */
  } finally {
    publishing.value = false
  }
}

async function onWithdraw() {
  if (!currentLoadedId.value) return
  try {
    await ElMessageBox.confirm('下架后读者将无法再看到这篇文章，确定下架吗？', '下架文章', {
      type: 'warning',
      confirmButtonText: '下架',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await withdrawArticle(currentLoadedId.value)
    articleStatus.value = 'OFFLINE'
    ElMessage.success('已下架，可在创作者中心重新发布')
  } catch {
    /* 拦截器已提示 */
  }
}

async function onAppeal() {
  if (!currentLoadedId.value) return
  try {
    await ElMessageBox.confirm(
      '确认提交整改申诉？申诉后文章进入待复审状态，由管理员复审决定是否恢复展示。',
      '提交整改申诉',
      { type: 'warning', confirmButtonText: '提交申诉', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  appealing.value = true
  try {
    clearTimeout(debounceTimer)
    await waitPendingAutosave()
    if (!form.title.trim() || !form.content.trim()) {
      ElMessage.warning('申诉前请先完善标题与正文')
      return
    }
    // 申诉前先落库未保存改动，确保管理员复审看到的是最新内容
    const complete = captureSave()
    if (isDirty()) {
      await updateArticle(currentLoadedId.value, payload())
      if (!complete()) return
    }
    await appealArticle(currentLoadedId.value)
    articleStatus.value = 'PENDING_REVIEW'
    ElMessage.success('申诉已提交，等待管理员复审')
  } catch {
    /* 拦截器已提示 */
  } finally {
    appealing.value = false
  }
}

async function onDelete() {
  if (!currentLoadedId.value) return
  try {
    await ElMessageBox.confirm(
      `确定删除《${form.title || FALLBACK_TITLE}》吗？删除后不可恢复。`,
      '删除文章',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await deleteArticle(currentLoadedId.value)
    ElMessage.success('已删除')
    leaveGuardEnabled = false
    router.replace('/creator')
  } catch {
    /* 拦截器已提示 */
  }
}

/* ---- 离开守卫：有未保存改动时确认 ---- */
let leaveGuardEnabled = true

onBeforeRouteLeave(async () => {
  if (!leaveGuardEnabled) return true
  if (!createdLocally.value || !isDirty()) return true
  try {
    await ElMessageBox.confirm(
      '还有内容尚未保存，离开前要保存吗？',
      '未保存提醒',
      {
        type: 'warning',
        confirmButtonText: '保存并离开',
        cancelButtonText: '不保存直接离开',
        distinguishCancelAndClose: true
      }
    )
    await waitPendingAutosave()
    if (isDirty()) await runAutosave()
    return !isDirty()
  } catch (action) {
    return action === 'cancel'
  }
})

/* ---- 编辑器图片上传（/api/v1/media/upload 真实 MinIO） ---- */
const uploadingImg = ref(false)

async function onUploadImg(files, callback) {
  const list = Array.isArray(files) ? files : [files]
  const urls = []
  uploadingImg.value = true
  try {
    for (const file of list) {
      const media = await uploadImage(file)
      if (media?.url) urls.push(media.url)
    }
    callback(urls)
  } catch {
    ElMessage.error('图片上传失败，请重试')
  } finally {
    uploadingImg.value = false
  }
}

onMounted(() => {
  loadMeta()
})

onBeforeUnmount(() => {
  editorEpoch++
  clearTimeout(debounceTimer)
})

const autosaveText = computed(() => {
  if (autosaveState.value === 'dirty') return '有未保存的改动'
  if (autosaveState.value === 'saving') return '自动保存中…'
  if (autosaveState.value === 'saved' && lastSavedAt.value) return `已自动保存 ${lastSavedAt.value}`
  if (autosaveState.value === 'error') return '自动保存失败，请检查网络后手动保存'
  return !currentLoadedId.value ? '填写标题与正文后自动保存' : '暂无改动'
})

const publishBtnText = computed(() => {
  if (articleStatus.value === 'OFFLINE') return '重新发布'
  // 已发布文章主按钮只做内容更新，不再触发发布接口
  if (articleStatus.value === 'PUBLISHED') return '保存更新'
  return '立即发布'
})

const canShowPublish = computed(
  () => articleStatus.value !== 'TAKEDOWN' && articleStatus.value !== 'PENDING_REVIEW'
)
</script>

<template>
  <div class="portal-container">
    <div v-loading="pageLoading" class="editor-page-wrap">
      <template v-if="!loadFailed">
        <!-- 违规下架原因高亮 -->
        <el-alert
          v-if="articleStatus === 'TAKEDOWN'"
          class="takedown-alert"
          type="error"
          :closable="false"
          show-icon
        >
          <template #title>该文章因违规被下架，读者无法查看</template>
          <div class="takedown-reason">
            下架原因：{{ takedownReason || '未填写' }}。请修改内容后重新提交申诉，复审通过将恢复展示。
          </div>
        </el-alert>
        <el-alert
          v-else-if="articleStatus === 'PENDING_REVIEW'"
          class="takedown-alert"
          type="warning"
          :closable="false"
          show-icon
          title="整改申诉已提交，等待管理员复审；复审通过前读者无法查看该文章"
        />

        <div class="editor-page">
          <!-- 顶部工具行 -->
          <div class="editor-header">
            <el-tag
              v-if="STATUS_MAP[articleStatus]"
              :type="STATUS_MAP[articleStatus].type"
              effect="light"
              round
            >{{ STATUS_MAP[articleStatus].text }}</el-tag>
            <span class="autosave-hint" :class="{ 'autosave-hint--saving': autosaveState === 'saving' }">
              {{ autosaveText }}
            </span>
            <span class="editor-header__spacer"></span>
            <el-button plain round @click="manualSave">
              {{ articleStatus === 'TAKEDOWN' ? '保存修改' : '保存草稿' }}
            </el-button>
            <el-button
              v-if="articleStatus === 'TAKEDOWN'"
              type="danger"
              :loading="appealing"
              round
              @click="onAppeal"
            >重新提交申诉</el-button>
            <template v-else>
              <el-button
                v-if="articleStatus === 'PUBLISHED'"
                type="warning"
                plain
                round
                @click="onWithdraw"
              >下架</el-button>
              <el-button
                v-if="canShowPublish"
                type="primary"
                round
                :loading="publishing"
                @click="onPublish"
              >
                {{ publishBtnText }}
              </el-button>
            </template>
            <el-button type="danger" plain round @click="onDelete">删除</el-button>
          </div>

          <!-- 标题 -->
          <el-input
            v-model="form.title"
            class="editor-title-input"
            placeholder="请输入文章标题（必填，最多 120 字）"
            maxlength="120"
            show-word-limit
          />

          <!-- Markdown 编辑器 -->
          <MdEditor
            v-model="form.content"
            class="editor-md"
            placeholder="开始创作吧，支持 Markdown 语法，可直接粘贴或上传图片"
            :style="{ height: '560px' }"
            @on-upload-img="onUploadImg"
          />

          <!-- 发布设置 -->
          <div class="editor-side-form">
            <el-row :gutter="24">
              <el-col :span="10">
                <el-form label-position="top">
                  <el-form-item label="封面图">
                    <ImageUploader v-model="form.coverUrl" :width="220" :height="110" tip="封面比例约 2:1（jpg/png/webp/gif，≤5MB）" />
                  </el-form-item>
                </el-form>
              </el-col>
              <el-col :span="14">
                <el-form label-position="top">
                  <el-form-item label="文章摘要">
                    <el-input
                      v-model="form.summary"
                      type="textarea"
                      :rows="3"
                      maxlength="255"
                      show-word-limit
                      placeholder="展示在列表与分享卡片中的摘要（可选）"
                    />
                  </el-form-item>
                  <el-form-item label="分类">
                    <el-select
                      v-model="form.categoryId"
                      placeholder="选择分类（可选）"
                      clearable
                      style="width: 100%"
                    >
                      <el-option
                        v-for="cat in categories"
                        :key="cat.id"
                        :label="cat.name"
                        :value="cat.id"
                      />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="标签">
                    <el-select
                      v-model="form.tags"
                      multiple
                      filterable
                      allow-create
                      default-first-option
                      :reserve-keyword="false"
                      placeholder="输入或选择标签（回车创建）"
                      style="width: 100%"
                    >
                      <el-option v-for="tag in existingTags" :key="tag" :label="tag" :value="tag" />
                    </el-select>
                  </el-form-item>
                </el-form>
              </el-col>
            </el-row>
          </div>
        </div>
      </template>

      <el-empty v-else description="文章不存在或无权访问">
        <el-button type="primary" plain round @click="router.replace('/creator')">返回创作者中心</el-button>
      </el-empty>
    </div>
  </div>
</template>

<style scoped>
.editor-page-wrap {
  --yx-line: #e8eeec;
  --yx-tint: rgba(8, 126, 112, 0.06);
  min-height: 320px;
}

.editor-page {
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 20px 24px 26px;
}

.editor-header {
  display: flex;
  align-items: center;
  gap: 14px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}

.editor-header__spacer {
  flex: 1;
}

.autosave-hint {
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
  white-space: nowrap;
  background: var(--yx-tint);
  padding: 4px 12px;
  border-radius: 999px;
}

.autosave-hint--saving {
  color: var(--el-color-primary);
  font-weight: 500;
}

.editor-title-input {
  margin-bottom: 14px;
}

.editor-title-input :deep(.el-input__wrapper) {
  box-shadow: none;
  background: transparent;
  padding-left: 2px;
}

.editor-title-input :deep(.el-input__inner) {
  font-size: 26px;
  font-weight: 700;
  font-family: 'Noto Serif SC', 'Source Han Serif SC', 'Songti SC', 'STSong', 'SimSun', Georgia, serif;
}

.editor-title-input :deep(.el-input__inner::placeholder) {
  font-family: inherit;
  font-weight: 400;
  color: var(--portal-text-muted, #8a8f99);
}

.editor-md {
  border-radius: 12px;
  border: 1px solid var(--yx-line);
  overflow: hidden;
}

.editor-md :deep(.md-editor-footer) {
  border-radius: 0 0 12px 12px;
}

/* 发布设置面板 */
.editor-side-form {
  margin-top: 18px;
  border-top: 1px dashed var(--el-border-color-lighter, #e4e7ed);
  padding-top: 18px;
  background: linear-gradient(180deg, var(--yx-tint), transparent 70%);
  margin-left: -24px;
  margin-right: -24px;
  margin-bottom: -26px;
  padding-left: 24px;
  padding-right: 24px;
  padding-bottom: 26px;
  border-radius: 0 0 14px 14px;
}

.takedown-alert {
  margin-bottom: 16px;
}

.takedown-reason {
  font-size: 13px;
  line-height: 1.7;
}

/* 窄屏：发布设置列堆叠 */
@media (max-width: 768px) {
  .editor-page {
    padding: 16px 14px 20px;
    border-radius: 12px;
  }

  .editor-side-form {
    margin-left: -14px;
    margin-right: -14px;
    margin-bottom: -20px;
    padding-left: 14px;
    padding-right: 14px;
    padding-bottom: 20px;
    border-radius: 0 0 12px 12px;
  }

  .editor-side-form :deep(.el-col-10),
  .editor-side-form :deep(.el-col-14) {
    flex: 0 0 100%;
    max-width: 100%;
  }

  .editor-title-input :deep(.el-input__inner) {
    font-size: 21px;
  }
}
</style>
