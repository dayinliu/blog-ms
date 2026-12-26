<template>
  <div class="page-card">
    <!-- 搜索 -->
    <div class="toolbar">
      <el-select
        v-model="query.status"
        placeholder="账号状态"
        clearable
        style="width: 130px"
        @change="search"
      >
        <el-option label="正常" value="ACTIVE" />
        <el-option label="已封禁" value="BANNED" />
      </el-select>
      <el-input
        v-model="query.keyword"
        placeholder="按用户名/昵称搜索"
        clearable
        style="width: 240px"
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

    <!-- 用户表格 -->
    <el-table :data="rows" v-loading="loading">
      <el-table-column label="ID" prop="id" width="80" />
      <el-table-column label="头像" width="70">
        <template #default="{ row }">
          <el-avatar :size="34" :src="row.avatarUrl || undefined">
            {{ (row.nickname || row.username || '?').slice(0, 1).toUpperCase() }}
          </el-avatar>
        </template>
      </el-table-column>
      <el-table-column label="用户名" prop="username" min-width="130" show-overflow-tooltip />
      <el-table-column label="昵称" min-width="130" show-overflow-tooltip>
        <template #default="{ row }">{{ row.nickname || '-' }}</template>
      </el-table-column>
      <el-table-column label="角色" width="90">
        <template #default="{ row }">
          <el-tag :type="row.role === 'ADMIN' ? 'warning' : 'info'" size="small">
            {{ row.role === 'ADMIN' ? '管理员' : '用户' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="账号状态" width="110">
        <template #default="{ row }">
          <el-tooltip
            v-if="row.status === 'BANNED' && row.banReason"
            :content="`封禁原因：${row.banReason}${row.bannedAt ? `（${formatDateTime(row.bannedAt)}）` : ''}`"
            placement="top"
          >
            <el-tag type="danger" size="small">已封禁</el-tag>
          </el-tooltip>
          <el-tag v-else-if="row.status === 'BANNED'" type="danger" size="small">已封禁</el-tag>
          <el-tag v-else type="success" size="small">正常</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="封禁原因" min-width="160" show-overflow-tooltip>
        <template #default="{ row }">
          <template v-if="row.status === 'BANNED'">
            <div class="ban-cell">
              <div class="ban-reason ellipsis-1">{{ row.banReason || '-' }}</div>
              <div v-if="row.bannedAt" class="ban-time">{{ formatDateTime(row.bannedAt) }}</div>
            </div>
          </template>
          <span v-else class="muted">-</span>
        </template>
      </el-table-column>
      <el-table-column label="注册时间" width="150">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="210" fixed="right">
        <template #default="{ row }">
          <el-tooltip
            v-if="row.status !== 'BANNED' && isSelf(row)"
            content="不能封禁当前登录的管理员账号"
            placement="top"
          >
            <span class="disabled-btn-wrap">
              <el-button size="small" type="danger" text disabled>封禁</el-button>
            </span>
          </el-tooltip>
          <el-button
            v-else-if="row.status !== 'BANNED'"
            size="small"
            type="danger"
            text
            @click="openBan(row)"
          >
            封禁
          </el-button>
          <el-button v-else size="small" type="success" text @click="doUnban(row)">
            解封
          </el-button>
          <el-button
            v-if="row.role === 'USER'"
            size="small"
            type="warning"
            text
            @click="confirmRole(row, 'ADMIN')"
          >
            设为管理员
          </el-button>
          <el-button v-else size="small" type="info" text @click="confirmRole(row, 'USER')">
            降为用户
          </el-button>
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

    <!-- 封禁弹窗（原因必填） -->
    <el-dialog
      v-model="banDialog.visible"
      :title="`封禁用户「${banDialog.row?.username || ''}」`"
      width="480px"
      :close-on-click-modal="false"
      @closed="resetBan"
    >
      <el-form @submit.prevent>
        <el-form-item label="封禁原因" label-width="88px" required>
          <el-input
            v-model="banDialog.reason"
            type="textarea"
            :rows="4"
            maxlength="200"
            show-word-limit
            placeholder="必填：请填写封禁依据，将展示给被封禁用户"
          />
        </el-form-item>
      </el-form>
      <el-alert
        title="封禁后该用户立即无法登录与发文/评论（网关与登录双重拦截），解封后恢复。"
        type="warning"
        :closable="false"
        show-icon
      />
      <template #footer>
        <el-button @click="banDialog.visible = false">取消</el-button>
        <el-button type="danger" :loading="banDialog.saving" @click="submitBan">
          确认封禁
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listUsers, changeUserRole, banUser, unbanUser } from '@/api/admin'
import { useAuthStore } from '@/stores/auth'
import { formatDateTime } from '@/utils/format'

const auth = useAuthStore()
const query = reactive({ page: 1, size: 10, keyword: '', status: '' })
const rows = ref([])
const total = ref(0)
const loading = ref(false)

const banDialog = reactive({ visible: false, row: null, reason: '', saving: false })

function isSelf(row) {
  return auth.user?.id === row.id
}

async function load() {
  loading.value = true
  try {
    const page = await listUsers({
      page: query.page,
      size: query.size,
      keyword: query.keyword.trim() || undefined,
      status: query.status || undefined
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

function openBan(row) {
  banDialog.row = row
  banDialog.reason = ''
  banDialog.visible = true
}

function resetBan() {
  banDialog.row = null
  banDialog.reason = ''
}

async function submitBan() {
  const reason = banDialog.reason.trim()
  if (!reason) {
    ElMessage.warning('请填写封禁原因（必填）')
    return
  }
  banDialog.saving = true
  try {
    await banUser(banDialog.row.id, reason)
    ElMessage.success(`已封禁用户「${banDialog.row.username}」`)
    banDialog.visible = false
    load()
  } catch {
    // 错误已由拦截器提示
  } finally {
    banDialog.saving = false
  }
}

async function doUnban(row) {
  try {
    await ElMessageBox.confirm(
      `确定解封用户「${row.username}」吗？解封后该用户可正常登录与发文。`,
      '解封确认',
      { type: 'success', confirmButtonText: '解封', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await unbanUser(row.id)
    ElMessage.success(`已解封用户「${row.username}」`)
    load()
  } catch {
    // 错误已由拦截器提示
  }
}

async function confirmRole(row, role) {
  const isSelfRow = isSelf(row)
  const actionText = role === 'ADMIN' ? '设为管理员' : '降为普通用户'
  try {
    await ElMessageBox.confirm(
      isSelfRow && role === 'USER'
        ? `当前登录账号「${row.username}」将被降为普通用户，降级后你可能失去后台访问权限，确定继续吗？`
        : `确定将用户「${row.username}」${actionText}吗？`,
      '角色变更确认',
      {
        type: 'warning',
        confirmButtonText: '确定',
        cancelButtonText: '取消'
      }
    )
  } catch {
    return
  }
  try {
    await changeUserRole(row.id, role)
    ElMessage.success(`已将「${row.username}」${actionText}`)
    // 自己降级后本地登录态角色同步为 USER，路由守卫会拦截后续访问
    if (isSelfRow) {
      auth.updateUser({ role })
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

.disabled-btn-wrap {
  display: inline-block;
  margin-right: 12px;
}

.ban-cell {
  min-width: 0;
  line-height: 1.5;
}

.ban-reason {
  font-size: 13px;
  color: #262626;
}

.ban-time {
  font-size: 12px;
  color: #bfbfbf;
}

.muted {
  color: #bfbfbf;
}
</style>
