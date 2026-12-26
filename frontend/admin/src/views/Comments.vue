<template>
  <div class="page-card">
    <!-- 状态筛选 + 关键词 -->
    <div class="toolbar">
      <el-radio-group v-model="query.status" @change="search">
        <el-radio-button value="">全部</el-radio-button>
        <el-radio-button value="PENDING">待审核</el-radio-button>
        <el-radio-button value="APPROVED">已通过</el-radio-button>
        <el-radio-button value="REJECTED">已隐藏</el-radio-button>
      </el-radio-group>
      <el-input
        v-model="query.keyword"
        placeholder="按评论内容搜索"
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
      <el-button :icon="Refresh" circle @click="load" />
    </div>

    <!-- 评论列表 -->
    <el-table :data="rows" v-loading="loading">
      <el-table-column label="评论人" width="140" show-overflow-tooltip>
        <template #default="{ row }">
          {{ row.nickname || row.username || `用户#${row.userId}` }}
        </template>
      </el-table-column>
      <el-table-column label="内容" min-width="260" show-overflow-tooltip>
        <template #default="{ row }">{{ row.content }}</template>
      </el-table-column>
      <el-table-column label="文章" width="110" show-overflow-tooltip>
        <template #default="{ row }">文章#{{ row.articleId }}</template>
      </el-table-column>
      <el-table-column label="状态" width="96">
        <template #default="{ row }">
          <el-tag :type="statusTag(row.status)" size="small">{{ statusText(row.status) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="评论时间" width="160">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="200" fixed="right">
        <template #default="{ row }">
          <el-button
            v-if="row.status === 'PENDING'"
            size="small"
            type="success"
            text
            @click="review(row, 'approve')"
          >
            通过
          </el-button>
          <el-button
            v-if="row.status === 'PENDING' || row.status === 'APPROVED'"
            size="small"
            type="warning"
            text
            @click="review(row, 'reject')"
          >
            隐藏
          </el-button>
          <el-button
            v-if="row.status === 'REJECTED'"
            size="small"
            type="success"
            text
            @click="review(row, 'approve')"
          >
            恢复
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
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listComments, approveComment, rejectComment, deleteComment } from '@/api/admin'
import { formatDateTime } from '@/utils/format'

const query = reactive({ page: 1, size: 10, status: '', keyword: '' })
const rows = ref([])
const total = ref(0)
const loading = ref(false)

function statusText(status) {
  if (status === 'PENDING') return '待审核'
  if (status === 'APPROVED') return '已通过'
  if (status === 'REJECTED') return '已隐藏'
  return status || '-'
}

function statusTag(status) {
  if (status === 'PENDING') return 'warning'
  if (status === 'APPROVED') return 'success'
  return 'danger'
}

async function load() {
  loading.value = true
  try {
    const page = await listComments({
      page: query.page,
      size: query.size,
      status: query.status || undefined,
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

async function review(row, action) {
  const isApprove = action === 'approve'
  try {
    await ElMessageBox.confirm(
      isApprove
        ? `确定${row.status === 'REJECTED' ? '恢复' : '通过'}「${row.nickname || row.username || `用户#${row.userId}`}」的评论吗？`
        : `确定隐藏该评论吗？隐藏后前台不可见，作者可保留内容。`,
      isApprove ? '通过确认' : '隐藏确认',
      {
        type: isApprove ? 'success' : 'warning',
        confirmButtonText: isApprove ? (row.status === 'REJECTED' ? '恢复' : '通过') : '隐藏',
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }
  try {
    if (isApprove) {
      await approveComment(row.id)
      ElMessage.success(row.status === 'REJECTED' ? '已恢复展示' : '已通过')
    } else {
      await rejectComment(row.id)
      ElMessage.success('已隐藏')
    }
    load()
  } catch {
    // 错误已由拦截器提示
  }
}

async function doDelete(row) {
  try {
    await ElMessageBox.confirm(
      '确定删除该评论吗？删除后前台不再展示且不可恢复。',
      '删除确认',
      { type: 'error', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await deleteComment(row.id)
    ElMessage.success('已删除')
    if (rows.value.length === 1 && query.page > 1) {
      query.page -= 1
    }
    load()
  } catch {
    // 错误已由拦截器提示
  }
}

onMounted(load)
</script>

<style scoped>
.toolbar-spacer {
  flex: 1;
}

.muted {
  color: #bfbfbf;
}
</style>
