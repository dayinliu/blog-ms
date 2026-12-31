<template>
  <div class="dashboard">
    <!-- 运营指标分组卡片 -->
    <section v-for="group in statGroups" :key="group.title" class="stat-group">
      <div class="group-title">
        <el-icon><component :is="group.icon" /></el-icon>
        <span>{{ group.title }}</span>
      </div>
      <el-row :gutter="14">
        <el-col
          v-for="item in group.cards"
          :key="item.key"
          :xs="12"
          :sm="8"
          :md="6"
          :xl="3"
          class="stat-col"
        >
          <div
            class="stat-card"
            :class="{ clickable: item.to }"
            @click="item.to && router.push(item.to)"
          >
            <div class="stat-icon" :style="{ background: item.color }">
              <el-icon><component :is="item.icon" /></el-icon>
            </div>
            <div>
              <div class="stat-value">{{ formatCount(stats[item.key]) }}</div>
              <div class="stat-label">{{ item.label }}</div>
            </div>
          </div>
        </el-col>
      </el-row>
    </section>

    <el-row :gutter="14" class="panels">
      <!-- 待处理举报快捷处置 -->
      <el-col :xs="24" :lg="12">
        <div class="page-card panel">
          <div class="panel-header">
            <h3>
              待处理举报
              <el-badge
                v-if="Number(stats.pendingReports) > 0"
                :value="stats.pendingReports"
                class="panel-badge"
              />
            </h3>
            <el-button text type="primary" @click="router.push('/reports')">
              进入举报管理
            </el-button>
          </div>
          <el-empty
            v-if="!loading && !(stats.recentReports && stats.recentReports.length)"
            description="暂无待处理举报"
            :image-size="72"
          />
          <ul v-else v-loading="loading" class="pending-list">
            <li v-for="r in stats.recentReports || []" :key="r.id" class="pending-item">
              <div class="pending-main">
                <div class="report-line">
                  <el-tag :type="targetTypeTag(r.targetType)" size="small">
                    {{ targetTypeText(r.targetType) }}
                  </el-tag>
                  <el-tag type="danger" size="small" effect="plain">
                    {{ reasonTypeText(r.reasonType) }}
                  </el-tag>
                  <span class="report-target ellipsis-1">
                    {{ r.targetTitle || r.targetSnippet || `#${r.targetId}` }}
                  </span>
                </div>
                <div class="report-meta ellipsis-1">
                  {{ r.targetAuthorName || `用户#${r.targetAuthorId}` }} 被举报 ·
                  举报人 {{ r.reporterName || `用户#${r.reporterId}` }}
                </div>
              </div>
              <div class="pending-actions">
                <el-button size="small" type="primary" plain @click="openHandle(r)">
                  处置
                </el-button>
              </div>
            </li>
          </ul>
        </div>
      </el-col>

      <!-- 待审评论快捷审核 -->
      <el-col :xs="24" :lg="12">
        <div class="page-card panel">
          <div class="panel-header">
            <h3>待审评论</h3>
            <el-button text type="primary" @click="router.push('/comments')">
              审核队列
            </el-button>
          </div>
          <el-empty
            v-if="!loading && !(stats.pendingList && stats.pendingList.length)"
            description="暂无待审评论"
            :image-size="72"
          />
          <ul v-else v-loading="loading" class="pending-list">
            <li v-for="c in stats.pendingList || []" :key="c.id" class="pending-item">
              <div class="pending-main">
                <span class="pending-user">{{ c.nickname || c.username || `用户#${c.userId}` }}</span>
                <span class="pending-content ellipsis-2">{{ c.content }}</span>
              </div>
              <div class="pending-actions">
                <el-button size="small" type="success" plain @click="quickReview(c, 'approve')">
                  通过
                </el-button>
                <el-button size="small" type="danger" plain @click="quickReview(c, 'reject')">
                  隐藏
                </el-button>
              </div>
            </li>
          </ul>
        </div>
      </el-col>
    </el-row>

    <!-- 最近文章 -->
    <div class="page-card panel recent-panel">
      <div class="panel-header">
        <h3>最近文章</h3>
        <el-button text type="primary" @click="router.push('/articles')">查看全部</el-button>
      </div>
      <el-table :data="stats.recentArticles || []" v-loading="loading" size="large">
        <el-table-column label="标题" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            <el-link type="primary" :underline="false" @click="goEdit(row)">
              {{ row.title }}
            </el-link>
          </template>
        </el-table-column>
        <el-table-column label="作者" width="120" show-overflow-tooltip>
          <template #default="{ row }">
            {{ row.authorNickname || row.authorName || '-' }}
          </template>
        </el-table-column>
        <el-table-column prop="categoryName" label="分类" width="100" show-overflow-tooltip>
          <template #default="{ row }">{{ row.categoryName || '-' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="96">
          <template #default="{ row }">
            <el-tag v-if="row.status" :type="statusTag(row.status)" size="small">
              {{ statusText(row.status) }}
            </el-tag>
            <span v-else class="muted">-</span>
          </template>
        </el-table-column>
        <el-table-column label="阅读" width="80" align="right">
          <template #default="{ row }">{{ formatCount(row.viewCount) }}</template>
        </el-table-column>
        <el-table-column label="创建时间" width="110">
          <template #default="{ row }">{{ formatDate(row.createdAt) }}</template>
        </el-table-column>
      </el-table>
    </div>

    <!-- 一站式举报处置弹窗 -->
    <ReportHandleDialog
      v-model:visible="handleDialog.visible"
      :report="handleDialog.report"
      @handled="onHandled"
    />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { getDashboard, approveComment, rejectComment } from '@/api/admin'
import { formatCount, formatDate } from '@/utils/format'
import { targetTypeText, targetTypeTag } from '@/utils/targetType'
import ReportHandleDialog from '@/components/ReportHandleDialog.vue'

const router = useRouter()
const loading = ref(false)
const stats = ref({})

/** 运营指标分组：用户 / 内容 / 互动 / 待办（全部真实取自 /api/v1/admin/dashboard） */
const statGroups = [
  {
    title: '用户',
    icon: 'User',
    cards: [
      { key: 'userTotal', label: '用户总数', icon: 'User', color: '#722ed1' },
      { key: 'bannedUsers', label: '封禁用户', icon: 'CircleClose', color: '#f5222d' },
      { key: 'newUsers7d', label: '近7天新增', icon: 'UserFilled', color: '#13c2c2' }
    ]
  },
  {
    title: '内容',
    icon: 'Document',
    cards: [
      { key: 'articleTotal', label: '文章总数', icon: 'Document', color: '#406eff' },
      { key: 'publishedTotal', label: '已发布', icon: 'CircleCheck', color: '#52c41a' },
      { key: 'draftTotal', label: '草稿', icon: 'EditPen', color: '#8c8c8c' },
      { key: 'offlineTotal', label: '自主下架', icon: 'Hide', color: '#fa8c16' },
      { key: 'takedownArticles', label: '违规下架', icon: 'WarningFilled', color: '#f5222d' },
      { key: 'pendingReviewArticles', label: '申诉待复审', icon: 'RefreshLeft', color: '#fa541c' },
      { key: 'unreviewedArticles', label: '待巡检', icon: 'Search', color: '#faad14' },
      { key: 'mediaTotal', label: '媒体文件', icon: 'Picture', color: '#13c2c2' }
    ]
  },
  {
    title: '互动',
    icon: 'ChatDotRound',
    cards: [
      { key: 'totalViews', label: '总阅读', icon: 'View', color: '#406eff' },
      { key: 'totalLikes', label: '总点赞', icon: 'Star', color: '#eb2f96' },
      { key: 'totalFavorites', label: '总收藏', icon: 'CollectionTag', color: '#722ed1' },
      { key: 'totalFollows', label: '总关注', icon: 'Connection', color: '#52c41a' },
      { key: 'commentTotal', label: '评论总数', icon: 'ChatDotRound', color: '#fa8c16' }
    ]
  },
  {
    title: '待办',
    icon: 'Bell',
    cards: [
      {
        key: 'pendingComments',
        label: '待审评论',
        icon: 'ChatLineRound',
        color: '#fa8c16',
        to: '/comments'
      },
      {
        key: 'pendingReports',
        label: '待处理举报',
        icon: 'Warning',
        color: '#f5222d',
        to: '/reports'
      }
    ]
  }
]

const handleDialog = reactive({ visible: false, report: null })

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

async function load() {
  loading.value = true
  try {
    stats.value = await getDashboard()
  } catch {
    // 错误已由拦截器提示
  } finally {
    loading.value = false
  }
}

function goEdit(row) {
  router.push(`/articles/${row.id}/edit`)
}

function openHandle(report) {
  handleDialog.report = report
  handleDialog.visible = true
}

function onHandled() {
  load()
  window.dispatchEvent(new CustomEvent('reports:changed'))
}

async function quickReview(comment, action) {
  try {
    if (action === 'approve') {
      await approveComment(comment.id)
      ElMessage.success('已通过')
    } else {
      await rejectComment(comment.id)
      ElMessage.success('已隐藏')
    }
    load()
  } catch {
    // 错误已由拦截器提示
  }
}

onMounted(load)
</script>

<script>
export default { name: 'Dashboard' }
</script>

<style scoped>
.stat-group {
  margin-bottom: 4px;
}

.group-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 14px;
  font-weight: 600;
  color: #595959;
  margin: 10px 0;
}

.group-title:first-of-type {
  margin-top: 0;
}

.stat-col {
  margin-bottom: 14px;
}

.stat-card.clickable {
  cursor: pointer;
}

.stat-card.clickable:hover {
  box-shadow: 0 2px 10px rgba(64, 110, 255, 0.14);
}

.panels {
  margin-top: 4px;
}

.panel {
  min-height: 300px;
  margin-bottom: 14px;
}

.recent-panel {
  margin-bottom: 0;
}

.panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.panel-header h3 {
  margin: 0;
  font-size: 15px;
  display: flex;
  align-items: center;
  gap: 8px;
}

.panel-badge {
  transform: translateY(-2px);
}

.pending-list {
  list-style: none;
  margin: 0;
  padding: 0;
}

.pending-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px solid #f0f0f0;
}

.pending-item:last-child {
  border-bottom: none;
}

.pending-main {
  min-width: 0;
  flex: 1;
}

.pending-user {
  font-weight: 600;
  font-size: 13px;
  margin-right: 8px;
  color: #262626;
}

.pending-content {
  display: block;
  font-size: 13px;
  color: #595959;
  margin-top: 2px;
}

.pending-actions {
  flex-shrink: 0;
}

.report-line {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.report-target {
  font-size: 13px;
  font-weight: 600;
  color: #262626;
  min-width: 0;
}

.report-meta {
  font-size: 12px;
  color: #8c8c8c;
  margin-top: 4px;
}

.muted {
  color: #bfbfbf;
}
</style>
