<template>
  <div class="page-card">
    <!-- 筛选 + 操作 -->
    <div class="toolbar">
      <el-select
        v-model="query.status"
        placeholder="发布状态"
        clearable
        style="width: 130px"
        @change="search"
      >
        <el-option label="草稿" value="DRAFT" />
        <el-option label="已发布" value="PUBLISHED" />
        <el-option label="自主下架" value="OFFLINE" />
        <el-option label="违规下架" value="TAKEDOWN" />
        <el-option label="申诉待复审" value="PENDING_REVIEW" />
      </el-select>
      <el-select
        v-model="query.reviewStatus"
        placeholder="审核状态"
        clearable
        style="width: 130px"
        @change="search"
      >
        <el-option label="待巡检" value="UNREVIEWED" />
        <el-option label="审核合规" value="APPROVED" />
        <el-option label="审核驳回" value="REJECTED" />
      </el-select>
      <el-input
        v-model="query.keyword"
        placeholder="按标题/关键词搜索"
        clearable
        style="width: 220px"
        @keyup.enter="search"
        @clear="search"
      >
        <template #prefix><el-icon><Search /></el-icon></template>
      </el-input>
      <el-button type="primary" plain @click="search">
        <el-icon><Search /></el-icon>&nbsp;查询
      </el-button>
      <div class="toolbar-spacer" />
      <el-button @click="openCategoryDialog">
        <el-icon><FolderAdd /></el-icon>&nbsp;新增分类
      </el-button>
      <el-button type="primary" @click="router.push('/articles/new')">
        <el-icon><Plus /></el-icon>&nbsp;新建文章
      </el-button>
    </div>

    <!-- 文章表格 -->
    <el-table :data="rows" v-loading="loading">
      <el-table-column label="标题" min-width="200" show-overflow-tooltip>
        <template #default="{ row }">
          <el-link type="primary" :underline="false" class="title-link" @click="openPreview(row)">
            {{ row.title }}
          </el-link>
        </template>
      </el-table-column>
      <el-table-column label="作者" width="120" show-overflow-tooltip>
        <template #default="{ row }">
          {{ row.authorNickname || row.authorName || '-' }}
        </template>
      </el-table-column>
      <el-table-column label="分类" width="100" show-overflow-tooltip>
        <template #default="{ row }">{{ row.categoryName || '-' }}</template>
      </el-table-column>
      <el-table-column label="发布状态" width="104">
        <template #default="{ row }">
          <el-tooltip
            v-if="row.status === 'TAKEDOWN' && row.takedownReason"
            :content="`下架原因：${row.takedownReason}`"
            placement="top"
          >
            <el-tag :type="statusTag(row.status)" size="small">
              {{ statusText(row.status) }}
            </el-tag>
          </el-tooltip>
          <el-tag v-else :type="statusTag(row.status)" size="small">
            {{ statusText(row.status) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="审核状态" width="96">
        <template #default="{ row }">
          <el-tag
            v-if="row.reviewStatus"
            :type="reviewTag(row.reviewStatus)"
            size="small"
            effect="plain"
          >
            {{ reviewText(row.reviewStatus) }}
          </el-tag>
          <span v-else class="muted">-</span>
        </template>
      </el-table-column>
      <el-table-column label="阅读" width="76" align="right">
        <template #default="{ row }">{{ formatCount(row.viewCount) }}</template>
      </el-table-column>
      <el-table-column label="点赞" width="76" align="right">
        <template #default="{ row }">{{ formatCount(row.likeCount) }}</template>
      </el-table-column>
      <el-table-column label="评论" width="76" align="right">
        <template #default="{ row }">{{ formatCount(row.commentCount) }}</template>
      </el-table-column>
      <el-table-column label="创建时间" width="150">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="380" :fixed="narrow ? false : 'right'">
        <template #default="{ row }">
          <el-button size="small" type="primary" text @click="openPreview(row)">预览</el-button>
          <el-button size="small" type="primary" text @click="goEdit(row)">编辑</el-button>
          <el-button v-if="row.status === 'DRAFT'" size="small" type="success" text @click="doPublish(row)">
            发布
          </el-button>
          <el-button
            v-if="row.status === 'PUBLISHED'"
            size="small"
            type="warning"
            text
            @click="doWithdraw(row)"
          >
            撤下
          </el-button>
          <el-button
            v-if="canApprove(row)"
            size="small"
            type="success"
            text
            @click="doApprove(row)"
          >
            审核合规
          </el-button>
          <el-button
            v-if="['PUBLISHED', 'OFFLINE', 'PENDING_REVIEW'].includes(row.status)"
            size="small"
            type="danger"
            text
            @click="openTakedown(row)"
          >
            {{ row.status === 'PENDING_REVIEW' ? '驳回申诉' : '违规下架' }}
          </el-button>
          <el-button
            v-if="row.status === 'TAKEDOWN' || row.status === 'OFFLINE'"
            size="small"
            type="success"
            text
            @click="doRestore(row)"
          >
            恢复上架
          </el-button>
          <el-button size="small" type="danger" text @click="doDelete(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <!-- 分页 -->
    <div class="pager">
      <el-pagination
        v-model:current-page="query.page"
        v-model:page-size="query.size"
        :total="total"
        :page-sizes="[10, 20, 50]"
        layout="total, sizes, prev, pager, next, jumper"
        @size-change="load"
        @current-change="load"
      />
    </div>

    <!-- 正文预览抽屉 -->
    <el-drawer v-model="preview.visible" :title="preview.row?.title || '文章预览'" size="640px">
      <div v-if="preview.row" class="preview-body">
        <div class="preview-meta">
          <el-tag :type="statusTag(preview.row.status)" size="small">
            {{ statusText(preview.row.status) }}
          </el-tag>
          <el-tag
            v-if="preview.row.reviewStatus"
            :type="reviewTag(preview.row.reviewStatus)"
            size="small"
            effect="plain"
          >
            {{ reviewText(preview.row.reviewStatus) }}
          </el-tag>
          <el-alert
            v-if="preview.row.status === 'TAKEDOWN' && preview.row.takedownReason"
            :title="`违规下架原因：${preview.row.takedownReason}`"
            type="error"
            :closable="false"
            show-icon
            class="takedown-alert"
          />
        </div>
        <el-descriptions :column="2" size="small" border class="preview-desc">
          <el-descriptions-item label="作者">
            {{ preview.row.authorNickname || preview.row.authorName || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="分类">
            {{ preview.row.categoryName || '-' }}
          </el-descriptions-item>
          <el-descriptions-item label="阅读 / 点赞 / 评论">
            {{ preview.row.viewCount ?? 0 }} / {{ preview.row.likeCount ?? 0 }} /
            {{ preview.row.commentCount ?? 0 }}
          </el-descriptions-item>
          <el-descriptions-item label="创建时间">
            {{ formatDateTime(preview.row.createdAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="标签" :span="2">
            <el-tag
              v-for="t in preview.row.tags || []"
              :key="t"
              size="small"
              type="info"
              class="tag-item"
            >
              {{ t }}
            </el-tag>
            <span v-if="!(preview.row.tags && preview.row.tags.length)" class="muted">-</span>
          </el-descriptions-item>
        </el-descriptions>
        <el-empty
          v-if="!preview.row.content"
          description="暂无正文内容"
          :image-size="80"
        />
        <MdPreview
          v-else
          :model-value="preview.row.content"
          theme="light"
          class="preview-markdown"
        />
        <div class="preview-actions">
          <el-button @click="preview.visible = false">关闭</el-button>
          <el-button type="primary" @click="goEdit(preview.row)">编辑文章</el-button>
        </div>
      </div>
    </el-drawer>

    <!-- 违规下架弹窗（原因必填） -->
    <el-dialog
      v-model="takedownDialog.visible"
      :title="`违规下架「${takedownDialog.row?.title || ''}」`"
      width="min(480px, 94vw)"
      :close-on-click-modal="false"
      @closed="resetTakedown"
    >
      <el-form @submit.prevent>
        <el-form-item label="下架原因" label-width="88px" required>
          <el-input
            v-model="takedownDialog.reason"
            type="textarea"
            :rows="4"
            maxlength="200"
            show-word-limit
            placeholder="必填：请填写违规依据（如涉及内容、条款），将通知文章作者"
          />
        </el-form-item>
      </el-form>
      <el-alert
        title="下架后文章移出前台列表与搜索索引，并通过站内信通知作者，作者可申诉进入复审。"
        type="warning"
        :closable="false"
        show-icon
      />
      <template #footer>
        <el-button @click="takedownDialog.visible = false">取消</el-button>
        <el-button type="danger" :loading="takedownDialog.saving" @click="submitTakedown">
          确认下架
        </el-button>
      </template>
    </el-dialog>

    <!-- 新增分类弹窗 -->
    <el-dialog v-model="categoryDialog.visible" title="新增分类" width="420px">
      <el-form @submit.prevent>
        <el-form-item label="分类名称" label-width="84px">
          <el-input
            v-model="categoryDialog.name"
            placeholder="如：前端技术"
            maxlength="20"
            show-word-limit
            clearable
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="categoryDialog.visible = false">取消</el-button>
        <el-button type="primary" :loading="categoryDialog.saving" @click="saveCategory">
          保存
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { MdPreview } from 'md-editor-v3'
import 'md-editor-v3/lib/style.css'
import {
  listArticles,
  publishArticle,
  withdrawArticle,
  deleteArticle,
  approveArticle,
  takedownArticle,
  restoreArticle
} from '@/api/admin'
import { createCategory } from '@/api/category'
import { formatCount, formatDateTime } from '@/utils/format'

const router = useRouter()
const mobile = window.matchMedia('(max-width: 720px)')
const narrow = ref(mobile.matches)
function updateWidth() {
  narrow.value = mobile.matches
}
onMounted(() => mobile.addEventListener('change', updateWidth))
onBeforeUnmount(() => mobile.removeEventListener('change', updateWidth))

const query = reactive({ page: 1, size: 10, status: '', reviewStatus: '', keyword: '' })
const rows = ref([])
const total = ref(0)
const loading = ref(false)

const categoryDialog = reactive({ visible: false, name: '', saving: false })
const preview = reactive({ visible: false, row: null })
const takedownDialog = reactive({ visible: false, row: null, reason: '', saving: false })

function statusText(status) {
  return (
    {
      PUBLISHED: '已发布',
      DRAFT: '草稿',
      OFFLINE: '自主下架',
      TAKEDOWN: '违规下架',
      PENDING_REVIEW: '待复审'
    }[status] || status || '-'
  )
}

function statusTag(status) {
  return (
    {
      PUBLISHED: 'success',
      DRAFT: 'info',
      OFFLINE: 'warning',
      TAKEDOWN: 'danger',
      PENDING_REVIEW: 'primary'
    }[status] || 'info'
  )
}

function reviewText(reviewStatus) {
  return (
    {
      UNREVIEWED: '待巡检',
      APPROVED: '已合规',
      REJECTED: '已驳回'
    }[reviewStatus] || reviewStatus
  )
}

function reviewTag(reviewStatus) {
  return (
    {
      UNREVIEWED: 'warning',
      APPROVED: 'success',
      REJECTED: 'danger'
    }[reviewStatus] || 'info'
  )
}

/** 事后审核合规：申诉待复审的文章，或已发布但尚未巡检合规（含被驳回）的文章 */
function canApprove(row) {
  return (
    row.status === 'PENDING_REVIEW' ||
    (row.status === 'PUBLISHED' && row.reviewStatus !== 'APPROVED')
  )
}

async function load() {
  loading.value = true
  try {
    const page = await listArticles({
      page: query.page,
      size: query.size,
      status: query.status || undefined,
      reviewStatus: query.reviewStatus || undefined,
      keyword: query.keyword.trim() || undefined
    })
    rows.value = page?.list || []
    total.value = Number(page?.total || 0)
  } catch {
    // 错误已由拦截器提示
  } finally {
    loading.value = false
  }
}

function search() {
  query.page = 1
  load()
}

function goEdit(row) {
  router.push(`/articles/${row.id}/edit`)
}

function openPreview(row) {
  preview.row = row
  preview.visible = true
}

async function doPublish(row) {
  try {
    await ElMessageBox.confirm(`确定发布文章「${row.title}」吗？`, '发布确认', {
      type: 'warning',
      confirmButtonText: '发布',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await publishArticle(row.id)
    ElMessage.success('发布成功')
    load()
  } catch {
    // 错误已由拦截器提示
  }
}

async function doWithdraw(row) {
  try {
    await ElMessageBox.confirm(
      `确定撤下文章「${row.title}」吗？撤下后转为草稿，读者不可见，作者可再次发布。`,
      '撤下确认',
      { type: 'warning', confirmButtonText: '撤下', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await withdrawArticle(row.id)
    ElMessage.success('已撤下为草稿')
    load()
  } catch {
    // 错误已由拦截器提示
  }
}

async function doApprove(row) {
  try {
    await ElMessageBox.confirm(
      `确定对文章「${row.title}」执行审核合规吗？${
        row.status === 'PENDING_REVIEW' ? '申诉文章将复审上架并重新进入搜索。' : '文章将标记为审核通过。'
      }`,
      '审核合规确认',
      { type: 'success', confirmButtonText: '审核合规', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await approveArticle(row.id)
    ElMessage.success('已标记审核合规')
    load()
  } catch {
    // 错误已由拦截器提示
  }
}

function openTakedown(row) {
  takedownDialog.row = row
  takedownDialog.reason = ''
  takedownDialog.visible = true
}

function resetTakedown() {
  takedownDialog.row = null
  takedownDialog.reason = ''
}

async function submitTakedown() {
  const reason = takedownDialog.reason.trim()
  if (!reason) {
    ElMessage.warning('请填写下架原因（必填）')
    return
  }
  takedownDialog.saving = true
  try {
    await takedownArticle(takedownDialog.row.id, reason)
    ElMessage.success('已违规下架并通知作者')
    takedownDialog.visible = false
    load()
  } catch {
    // 错误已由拦截器提示
  } finally {
    takedownDialog.saving = false
  }
}

async function doRestore(row) {
  try {
    await ElMessageBox.confirm(
      `确定恢复上架文章「${row.title}」吗？恢复后重新进入前台列表与搜索索引。`,
      '恢复上架确认',
      { type: 'success', confirmButtonText: '恢复上架', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await restoreArticle(row.id)
    ElMessage.success('已恢复上架')
    load()
  } catch {
    // 错误已由拦截器提示
  }
}

async function doDelete(row) {
  try {
    await ElMessageBox.confirm(
      `确定删除文章「${row.title}」吗？删除后不可恢复。`,
      '删除确认',
      { type: 'error', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await deleteArticle(row.id)
    ElMessage.success('已删除')
    if (rows.value.length === 1 && query.page > 1) {
      query.page -= 1
    }
    load()
  } catch {
    // 错误已由拦截器提示
  }
}

function openCategoryDialog() {
  categoryDialog.name = ''
  categoryDialog.visible = true
}

async function saveCategory() {
  const name = categoryDialog.name.trim()
  if (!name) {
    ElMessage.warning('请输入分类名称')
    return
  }
  categoryDialog.saving = true
  try {
    await createCategory(name)
    ElMessage.success('分类创建成功')
    categoryDialog.visible = false
  } catch {
    // 错误已由拦截器提示
  } finally {
    categoryDialog.saving = false
  }
}

onMounted(load)
</script>

<style scoped>
.toolbar-spacer {
  flex: 1;
}

.title-link {
  font-weight: 500;
}

.tag-item {
  margin-right: 6px;
}

.muted {
  color: #bfbfbf;
}

.preview-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.preview-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.takedown-alert {
  width: 100%;
}

.preview-desc :deep(.el-descriptions__label) {
  width: 130px;
}

.preview-markdown {
  border: 1px solid #f0f0f0;
  border-radius: 6px;
}

.preview-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  padding-top: 4px;
}
</style>
