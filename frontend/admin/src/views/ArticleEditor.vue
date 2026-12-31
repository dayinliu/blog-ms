<template>
  <div class="editor-page">
    <div class="page-card editor-card">
      <!-- 顶部信息栏 -->
      <div class="editor-toolbar">
        <el-button :icon="Back" @click="router.push('/articles')">返回列表</el-button>
        <div class="editor-status">
          <el-tag v-if="articleId" :type="status === 'PUBLISHED' ? 'success' : 'info'">
            {{ statusLabel[status] || status }}
          </el-tag>
          <span v-else class="muted">新文章</span>
        </div>
        <div class="toolbar-spacer" />
        <el-button v-if="canPublish" :loading="saving" @click="save(false)">
          <el-icon><Collection /></el-icon>&nbsp;{{ status === 'DRAFT' ? '保存草稿' : '保存修改' }}
        </el-button>
        <el-button type="primary" :loading="saving" @click="save(true)">
          <el-icon><Promotion /></el-icon>&nbsp;{{ saveBtnText }}
        </el-button>
      </div>

      <!-- 表单区 -->
      <el-form label-position="top" class="editor-form">
        <el-form-item label="标题" required>
          <el-input v-model="form.title" placeholder="请输入文章标题" maxlength="120" show-word-limit />
        </el-form-item>
        <el-form-item label="摘要">
          <el-input
            v-model="form.summary"
            type="textarea"
            :rows="2"
            placeholder="显示在列表页/分享卡片的摘要（可留空由后端截取）"
            maxlength="300"
            show-word-limit
          />
        </el-form-item>

        <el-row :gutter="14">
          <el-col :xs="24" :md="8">
            <el-form-item label="分类">
              <el-select
                v-model="form.categoryId"
                placeholder="选择分类"
                clearable
                style="width: 100%"
              >
                <el-option
                  v-for="c in categories"
                  :key="c.id"
                  :label="`${c.name}（${c.count}）`"
                  :value="c.id"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="16">
            <el-form-item label="标签">
              <el-select
                v-model="form.tags"
                multiple
                filterable
                allow-create
                default-first-option
                placeholder="输入标签后回车创建，可多个"
                style="width: 100%"
              >
                <el-option v-for="t in knownTags" :key="t" :label="t" :value="t" />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>

        <el-form-item label="封面">
          <div class="cover-box">
            <el-upload
              :show-file-list="false"
              accept="image/jpeg,image/png,image/webp,image/gif"
              :http-request="uploadCover"
              :disabled="coverUploading"
            >
              <div class="cover-preview" v-loading="coverUploading">
                <img v-if="form.coverUrl" :src="form.coverUrl" alt="封面" />
                <div v-else class="cover-placeholder">
                  <el-icon :size="26"><UploadFilled /></el-icon>
                  <span>上传封面</span>
                </div>
              </div>
            </el-upload>
            <el-button
              v-if="form.coverUrl"
              text
              type="danger"
              size="small"
              @click="form.coverUrl = ''"
            >
              移除封面
            </el-button>
          </div>
        </el-form-item>

        <el-form-item label="正文（Markdown）" required>
          <MdEditor
            v-model="form.content"
            class="md-editor"
            editor-id="article-editor"
            placeholder="开始撰写正文，支持 Markdown 语法…"
            :toolbars="toolbars"
            :footers="['markdownTotal', '=', 'scrollSwitch']"
            :on-upload-img="onUploadImg"
            :style="{ height: '520px' }"
          />
        </el-form-item>
      </el-form>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Back } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { MdEditor } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import { createArticle, updateArticle, publishArticle } from '@/api/admin'
import { getArticleDetail } from '@/api/article'
import { listCategories } from '@/api/category'
import { listTags } from '@/api/tag'
import { uploadMedia } from '@/api/media'

const route = useRoute()
const router = useRouter()

// /articles/new 与 /articles/:id/edit 复用同一组件
const articleId = computed(() => {
  const raw = route.params.id
  const id = Number(Array.isArray(raw) ? raw[0] : raw)
  return Number.isInteger(id) && id > 0 ? id : null
})

/** 已加载/新建落地的文章 id：新建 replace 路由后避免 watch 重复加载 */
const loadedId = ref(null)

const form = reactive({
  title: '',
  summary: '',
  categoryId: null,
  tags: [],
  coverUrl: '',
  content: ''
})

const status = ref('DRAFT')
const categories = ref([])
const knownTags = ref([])
const saving = ref(false)
const coverUploading = ref(false)

const toolbars = [
  'bold', 'underline', 'italic', 'strikeThrough', '-',
  'title', 'sub', 'sup', 'quote', 'unorderedList', 'orderedList', 'task', '-',
  'codeRow', 'code', 'link', 'image', 'table', '-',
  'revoke', 'next', '=',
  'preview', 'htmlPreview'
]

async function loadMeta() {
  try {
    const [cats, tags] = await Promise.all([listCategories(), listTags()])
    categories.value = cats || []
    knownTags.value = (tags || []).map((t) => t.name)
  } catch {
    // 分类/标签加载失败不阻塞编辑
  }
}

async function loadArticle() {
  if (!articleId.value) return
  const targetId = articleId.value
  resetEditor()
  try {
    const detail = await getArticleDetail(targetId)
    if (articleId.value !== targetId) return
    form.title = detail.title || ''
    form.summary = detail.summary || ''
    form.categoryId = detail.categoryId ?? null
    form.tags = Array.isArray(detail.tags) ? [...detail.tags] : []
    form.coverUrl = detail.coverUrl || ''
    form.content = detail.content || ''
    status.value = detail.status || 'DRAFT'
    loadedId.value = targetId
  } catch {
    if (articleId.value !== targetId) return
    ElMessage.error('文章加载失败，可能已被删除')
    router.push('/articles')
  }
}

/** 切回新建态时完整重置表单与状态（路由复用组件实例） */
function resetEditor() {
  form.title = ''
  form.summary = ''
  form.categoryId = null
  form.tags = []
  form.coverUrl = ''
  form.content = ''
  status.value = 'DRAFT'
  loadedId.value = null
}

watch(
  () => route.params.id,
  () => {
    if (articleId.value) {
      // 切换到另一篇文章：重载目标文章
      if (articleId.value !== loadedId.value) loadArticle()
    } else if (loadedId.value !== null) {
      // 编辑态切回新建态：完整重置，防止复用上一篇文章内容
      resetEditor()
    }
  }
)

function validate() {
  if (!form.title.trim()) {
    ElMessage.warning('请输入文章标题')
    return false
  }
  if (!form.content.trim()) {
    ElMessage.warning('请输入正文内容')
    return false
  }
  return true
}

function buildPayload() {
  return {
    title: form.title.trim(),
    summary: form.summary.trim(),
    content: form.content,
    categoryId: form.categoryId || undefined,
    tags: (form.tags || []).map((t) => String(t).trim()).filter(Boolean),
    coverUrl: form.coverUrl || undefined
  }
}

const statusLabel = { DRAFT: '草稿', OFFLINE: '已撤下', PUBLISHED: '已发布', PENDING_REVIEW: '待复审', TAKEDOWN: '违规下架' }
const canPublish = computed(() => ['DRAFT', 'OFFLINE'].includes(status.value))
const saveBtnText = computed(() => canPublish.value ? '保存并发布' : '保存更新')

/** saveAndPublish=true 时保存后接着发布（已发布文章仅更新，绝不重复发布） */
async function save(saveAndPublish) {
  if (!validate()) return
  saving.value = true
  try {
    // 先落库（新建→POST 创建草稿；编辑→PUT 更新），再按需发布
    const saved = articleId.value
      ? await updateArticle(articleId.value, buildPayload())
      : await createArticle(buildPayload())
    const savedId = saved?.id ?? articleId.value
    // 已发布文章：仅保存更新，绝不再调用 /publish（重复发布会 409）
    if (status.value === 'PUBLISHED') {
      ElMessage.success('更新成功')
    } else if (saveAndPublish && savedId && canPublish.value) {
      await publishArticle(savedId)
      ElMessage.success('发布成功')
      status.value = 'PUBLISHED'
    } else {
      ElMessage.success('保存成功')
    }
    // 新建成功后把地址替换为编辑页，避免重复保存再建一篇
    if (!articleId.value && savedId) {
      loadedId.value = savedId
      router.replace(`/articles/${savedId}/edit`)
    }
  } catch {
    // 错误已由拦截器提示
  } finally {
    saving.value = false
  }
}

/** 封面上传（el-upload 自定义请求） */
async function uploadCover({ file }) {
  coverUploading.value = true
  try {
    const media = await uploadMedia(file)
    form.coverUrl = media?.url || ''
    ElMessage.success('封面上传成功')
  } catch {
    // 错误已由拦截器提示
  } finally {
    coverUploading.value = false
  }
}

/** md-editor-v3 编辑器内图片上传：对接 /api/v1/media/upload */
async function onUploadImg(files, callback) {
  const fileList = Array.from(files)
  const results = await Promise.allSettled(
    fileList.map(async (file) => {
      const media = await uploadMedia(file)
      return { url: media?.url || '', alt: file.name || 'image', title: file.name || 'image' }
    })
  )
  // 仅把成功拿到地址的图片回传编辑器（callback 只接受成功数组，见 md-editor-v3 README）
  const ok = results
    .filter((r) => r.status === 'fulfilled' && r.value?.url)
    .map((r) => r.value)
  if (!ok.length) {
    ElMessage.error('图片上传失败，请重试')
    return
  }
  if (ok.length < results.length) {
    ElMessage.warning('部分图片上传失败，已插入成功部分')
  }
  callback(ok)
}

onMounted(() => {
  loadMeta()
  loadArticle()
})
</script>

<style scoped>
.editor-page {
  min-height: 100%;
}

.editor-card {
  padding-bottom: 24px;
}

.editor-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
}

.toolbar-spacer {
  flex: 1;
}

.editor-status .muted {
  color: #8c8c8c;
  font-size: 13px;
}

.cover-box {
  display: flex;
  align-items: flex-end;
  gap: 10px;
}

.cover-preview {
  width: 220px;
  height: 110px;
  border: 1px dashed #d9d9d9;
  border-radius: 8px;
  overflow: hidden;
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  background: #fafafa;
}

.cover-preview:hover {
  border-color: #406eff;
}

.cover-preview img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.cover-placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6px;
  color: #8c8c8c;
  font-size: 12px;
}

.md-editor {
  border-radius: 8px;
}
</style>
