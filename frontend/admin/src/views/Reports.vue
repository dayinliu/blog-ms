<template>
  <div class="page-card">
    <!-- 筛选 -->
    <div class="toolbar">
      <el-radio-group v-model="query.status" @change="search">
        <el-radio-button value="">全部</el-radio-button>
        <el-radio-button value="PENDING">待处理</el-radio-button>
        <el-radio-button value="PROCESSING">处置中</el-radio-button>
        <el-radio-button value="RESOLVED">已处置</el-radio-button>
        <el-radio-button value="DISMISSED">已忽略</el-radio-button>
      </el-radio-group>
      <el-select
        v-model="query.targetType"
        placeholder="全部目标类型"
        clearable
        style="width: 150px"
        @change="search"
      >
        <el-option label="文章举报" value="ARTICLE" />
        <el-option label="评论举报" value="COMMENT" />
        <el-option label="私信举报" value="MESSAGE" />
      </el-select>
      <div class="toolbar-spacer" />
      <el-button :icon="Refresh" circle @click="load" />
    </div>

    <!-- 举报列表 -->
    <el-table :data="rows" v-loading="loading">
      <el-table-column label="ID" prop="id" width="70" />
      <el-table-column label="目标类型" width="92">
        <template #default="{ row }">
          <el-tag :type="targetTypeTag(row.targetType)" size="small">
            {{ targetTypeText(row.targetType) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="被举报内容" min-width="220">
        <template #default="{ row }">
          <div class="target-cell">
            <div v-if="row.targetTitle" class="target-title ellipsis-1">{{ row.targetTitle }}</div>
            <div v-if="row.targetSnippet" class="target-snippet ellipsis-1">
              {{ row.targetSnippet }}
            </div>
            <span v-if="!row.targetTitle && !row.targetSnippet" class="muted">-</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="被举报作者" width="130" show-overflow-tooltip>
        <template #default="{ row }">
          {{ row.targetAuthorName || `用户#${row.targetAuthorId}` }}
        </template>
      </el-table-column>
      <el-table-column label="举报人" width="120" show-overflow-tooltip>
        <template #default="{ row }">{{ row.reporterName || `用户#${row.reporterId}` }}</template>
      </el-table-column>
      <el-table-column label="举报理由" min-width="160">
        <template #default="{ row }">
          <el-tooltip
            :content="row.reasonDetail || '无补充说明'"
            placement="top"
            :disabled="!row.reasonDetail"
          >
            <span class="reason-cell">
              <el-tag type="danger" size="small" effect="plain">
                {{ reasonTypeText(row.reasonType) }}
              </el-tag>
            </span>
          </el-tooltip>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="92">
        <template #default="{ row }">
          <el-tag :type="statusTag(row.status)" size="small">{{ statusText(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="举报时间" width="150">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="处置记录" min-width="180">
        <template #default="{ row }">
          <template v-if="row.status && row.status !== 'PENDING'">
            <div class="handle-cell">
              <div class="ellipsis-1">
                {{ actionText(row.handleAction) }}{{ row.handleNote ? ` · ${row.handleNote}` : '' }}
              </div>
              <div class="handle-meta">
                {{ formatDateTime(row.handledAt) }}
              </div>
            </div>
          </template>
          <span v-else class="muted">-</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="130" fixed="right">
        <template #default="{ row }">
          <el-button
            v-if="row.status === 'PENDING'"
            size="small"
            type="primary"
            @click="openHandle(row)"
          >
            处置
          </el-button>
          <el-button
            v-else-if="row.status === 'PROCESSING'"
            size="small"
            type="warning"
            plain
            @click="onRelease(row)"
          >
            释放抢占
          </el-button>
          <span v-else class="muted">-</span>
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

    <!-- 一站式处置弹窗 -->
    <ReportHandleDialog
      v-model:visible="handleDialog.visible"
      :report="handleDialog.report"
      @handled="onHandled"
    />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listReports, releaseReport } from '@/api/admin'
import { formatDateTime } from '@/utils/format'
import { targetTypeText, targetTypeTag } from '@/utils/targetType'
import ReportHandleDialog from '@/components/ReportHandleDialog.vue'

const query = reactive({ page: 1, size: 10, status: '', targetType: '' })
const rows = ref([])
const total = ref(0)
const loading = ref(false)

const handleDialog = reactive({ visible: false, report: null })

function statusText(status) {
  return (
    {
      PENDING: '待处理',
      PROCESSING: '处置中',
      RESOLVED: '已处置',
      DISMISSED: '已忽略'
    }[status] || status || '-'
  )
}

function statusTag(status) {
  return (
    {
      PENDING: 'danger',
      PROCESSING: 'warning',
      RESOLVED: 'success',
      DISMISSED: 'info'
    }[status] || 'info'
  )
}

function reasonTypeText(type) {
  return (
    {
      SPAM: '垃圾营销',
      ABUSE: '辱骂攻击',
      ILLEGAL: '违法违规',
      PLAGIARISM: '抄袭搬运',
      OTHER: '其他'
    }[type] || type || '-'
  )
}

function actionText(action) {
  return (
    {
      DISMISS: '忽略举报',
      NONE: '记录备注',
      TAKEDOWN_ARTICLE: '下架文章',
      HIDE_COMMENT: '隐藏评论',
      BAN_USER: '封禁作者',
      TAKEDOWN_AND_BAN: '下架文章并封禁作者',
      HIDE_AND_BAN: '隐藏评论并封禁作者'
    }[action] || action || '-'
  )
}

async function load() {
  loading.value = true
  try {
    const page = await listReports({
      page: query.page,
      size: query.size,
      status: query.status || undefined,
      targetType: query.targetType || undefined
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

function openHandle(row) {
  handleDialog.report = row
  handleDialog.visible = true
}

function onHandled() {
  // 处置成功后刷新列表，并同步侧边栏待处理红点
  load()
  window.dispatchEvent(new CustomEvent('reports:changed'))
}

async function onRelease(row) {
  try {
    await ElMessageBox.confirm(`确认释放举报 #${row.id} 的处置抢占并恢复为待处理？`, '释放抢占', {
      type: 'warning'
    })
    await releaseReport(row.id)
    ElMessage.success('已释放抢占，可重新处置')
    onHandled()
  } catch {
    // 取消或请求错误已由拦截器处理
  }
}

onMounted(load)
</script>

<style scoped>
.toolbar-spacer {
  flex: 1;
}

.target-cell {
  min-width: 0;
}

.target-title {
  font-weight: 600;
  color: #262626;
}

.target-snippet {
  color: #8c8c8c;
  font-size: 12px;
  margin-top: 2px;
}

.reason-cell {
  display: inline-flex;
}

.handle-cell {
  min-width: 0;
  font-size: 13px;
  line-height: 1.6;
}

.handle-meta {
  color: #bfbfbf;
  font-size: 12px;
}

.muted {
  color: #bfbfbf;
}
</style>
