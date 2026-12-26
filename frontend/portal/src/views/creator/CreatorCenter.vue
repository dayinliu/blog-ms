<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { EditPen, Document, MessageBox as MsgBoxIcon, Picture } from '@element-plus/icons-vue'
import { getMyArticles, getCreatorStats, publishArticle, withdrawArticle, appealArticle, deleteArticle } from '@/api/creator'
import { getMyMedia, deleteMedia } from '@/api/media'
import { formatDateTime, formatCount } from '@/utils/format'

const router = useRouter()

const STATUS_MAP = {
  DRAFT: { text: '草稿', type: 'info' },
  PUBLISHED: { text: '已发布', type: 'success' },
  OFFLINE: { text: '已下架', type: 'warning' },
  TAKEDOWN: { text: '违规下架', type: 'danger' },
  PENDING_REVIEW: { text: '待复审', type: 'warning' }
}

/* ---- Tab ---- */
const TABS = [
  { key: 'overview', label: '总览' },
  { key: 'articles', label: '文章管理' },
  { key: 'drafts', label: '草稿箱' },
  { key: 'media', label: '我的素材' }
]

const activeTab = ref('overview')

function switchTab(tab) {
  activeTab.value = tab
  if (tab === 'overview') loadStats()
  else if (tab === 'articles') { articleQuery.status = ''; loadMyArticles() }
  else if (tab === 'drafts') { draftPage.value = 1; loadDrafts() }
  else if (tab === 'media') { mediaPage.value = 1; loadMedia() }
}

/* ---- 总览统计 ---- */
const stats = ref(null)
const statsLoading = ref(false)

async function loadStats() {
  statsLoading.value = true
  try {
    stats.value = await getCreatorStats()
  } catch {
    stats.value = null
  } finally {
    statsLoading.value = false
  }
}

/* ---- 文章管理 ---- */
const PAGE_SIZE = 10

const articleLoading = ref(false)
const articleList = ref([])
const articleTotal = ref(0)
const articlePage = ref(1)
const articleQuery = reactive({ status: '', keyword: '' })

async function loadMyArticles() {
  articleLoading.value = true
  try {
    const data = await getMyArticles({
      page: articlePage.value,
      size: PAGE_SIZE,
      status: articleQuery.status || undefined,
      keyword: articleQuery.keyword.trim() || undefined
    })
    articleList.value = data?.list || []
    articleTotal.value = Number(data?.total) || 0
  } catch {
    articleList.value = []
    articleTotal.value = 0
  } finally {
    articleLoading.value = false
  }
}

function searchArticles() {
  articlePage.value = 1
  loadMyArticles()
}

function onArticlePageChange(p) {
  articlePage.value = p
  loadMyArticles()
}

/* ---- 草稿箱 ---- */
const draftLoading = ref(false)
const draftList = ref([])
const draftTotal = ref(0)
const draftPage = ref(1)

async function loadDrafts() {
  draftLoading.value = true
  try {
    const data = await getMyArticles({ page: draftPage.value, size: PAGE_SIZE, status: 'DRAFT' })
    draftList.value = data?.list || []
    draftTotal.value = Number(data?.total) || 0
  } catch {
    draftList.value = []
    draftTotal.value = 0
  } finally {
    draftLoading.value = false
  }
}

function onDraftPageChange(p) {
  draftPage.value = p
  loadDrafts()
}

/* ---- 行操作：发布 / 下架 / 申诉 / 删除 ---- */
async function onPublish(row) {
  try {
    await publishArticle(row.id)
    ElMessage.success('发布成功')
    reloadActiveList()
    loadStats()
  } catch {
    /* 拦截器已提示（TAKEDOWN 40301 引导申诉） */
  }
}

async function onWithdraw(row) {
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
    await withdrawArticle(row.id)
    ElMessage.success('已下架')
    reloadActiveList()
    loadStats()
  } catch {
    /* 拦截器已提示 */
  }
}

async function onAppeal(row) {
  try {
    await ElMessageBox.confirm(
      '确认对这篇文章提交整改申诉？申诉后文章进入待复审状态，由管理员复审。',
      '提交整改申诉',
      { type: 'warning', confirmButtonText: '提交申诉', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await appealArticle(row.id)
    ElMessage.success('申诉已提交，等待管理员复审')
    reloadActiveList()
    loadStats()
  } catch {
    /* 拦截器已提示 */
  }
}

async function onDelete(row) {
  try {
    await ElMessageBox.confirm(
      `确定删除《${row.title || '无标题草稿'}》吗？删除后不可恢复。`,
      '删除文章',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await deleteArticle(row.id)
    ElMessage.success('已删除')
    reloadActiveList()
    loadStats()
  } catch {
    /* 拦截器已提示 */
  }
}

function reloadActiveList() {
  if (activeTab.value === 'drafts') loadDrafts()
  else loadMyArticles()
}

function editArticle(row) {
  router.push(`/creator/editor/${row.id}`)
}

/* ---- 我的素材 ---- */
const mediaLoading = ref(false)
const mediaList = ref([])
const mediaTotal = ref(0)
const mediaPage = ref(1)

async function loadMedia() {
  mediaLoading.value = true
  try {
    const data = await getMyMedia({ page: mediaPage.value, size: 12 })
    mediaList.value = data?.list || []
    mediaTotal.value = Number(data?.total) || 0
  } catch {
    mediaList.value = []
    mediaTotal.value = 0
  } finally {
    mediaLoading.value = false
  }
}

function onMediaPageChange(p) {
  mediaPage.value = p
  loadMedia()
}

async function onDeleteMedia(media) {
  try {
    await ElMessageBox.confirm('确定删除这个素材文件吗？已引用它的文章图片将失效。', '删除素材', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await deleteMedia(media.id)
    ElMessage.success('素材已删除')
    loadMedia()
  } catch {
    /* 拦截器已提示 */
  }
}

async function copyMediaUrl(media) {
  try {
    await navigator.clipboard.writeText(media.url)
    ElMessage.success('链接已复制')
  } catch {
    ElMessage.warning('复制失败，请手动复制：' + media.url)
  }
}

onMounted(() => {
  loadStats()
})
</script>

<template>
  <div class="portal-container">
    <div class="creator-page">
      <!-- 卷首横幅 -->
      <header class="creator-hero">
        <div class="creator-hero__text">
          <h2 class="creator-hero__title">创作者中心</h2>
          <div class="creator-hero__sub">管理文章、草稿与素材，查看读者互动</div>
        </div>
        <el-button type="primary" round :icon="EditPen" class="creator-hero__write" @click="router.push('/creator/editor')">
          写文章
        </el-button>
      </header>

      <!-- Tab -->
      <div class="creator-tabs-wrap">
        <div class="feed-tabs">
          <div
            v-for="tab in TABS"
            :key="tab.key"
            class="feed-tabs__item"
            :class="{ active: activeTab === tab.key }"
            @click="switchTab(tab.key)"
          >
            {{ tab.label }}
          </div>
        </div>

        <!-- 总览 -->
        <div v-show="activeTab === 'overview'" v-loading="statsLoading" class="creator-panel">
          <template v-if="stats">
            <div class="creator-stats-row">
              <div class="creator-stat-card">
                <div class="creator-stat-card__num creator-stat-card__num--accent">
                  {{ formatCount(stats.totalViews) }}
                </div>
                <div class="creator-stat-card__label">总阅读</div>
              </div>
              <div class="creator-stat-card">
                <div class="creator-stat-card__num">{{ formatCount(stats.totalLikes) }}</div>
                <div class="creator-stat-card__label">总获赞</div>
              </div>
              <div class="creator-stat-card">
                <div class="creator-stat-card__num">{{ formatCount(stats.totalFavorites) }}</div>
                <div class="creator-stat-card__label">总收藏</div>
              </div>
              <div class="creator-stat-card">
                <div class="creator-stat-card__num">{{ formatCount(stats.totalComments) }}</div>
                <div class="creator-stat-card__label">总评论</div>
              </div>
              <div class="creator-stat-card">
                <div class="creator-stat-card__num">{{ formatCount(stats.followerCount) }}</div>
                <div class="creator-stat-card__label">粉丝数</div>
              </div>
            </div>
            <div class="creator-stats-row">
              <div class="creator-stat-card">
                <div class="creator-stat-card__num">{{ stats.totalArticles ?? 0 }}</div>
                <div class="creator-stat-card__label">文章总数</div>
              </div>
              <div class="creator-stat-card">
                <div class="creator-stat-card__num creator-stat-card__num--accent">
                  {{ stats.publishedCount ?? 0 }}
                </div>
                <div class="creator-stat-card__label">已发布</div>
              </div>
              <div class="creator-stat-card">
                <div class="creator-stat-card__num">{{ stats.draftCount ?? 0 }}</div>
                <div class="creator-stat-card__label">草稿</div>
              </div>
              <div class="creator-stat-card">
                <div class="creator-stat-card__num">{{ stats.offlineCount ?? 0 }}</div>
                <div class="creator-stat-card__label">已下架</div>
              </div>
              <div class="creator-stat-card">
                <div class="creator-stat-card__num" :class="{ 'creator-stat-card__num--danger': (stats.takedownCount ?? 0) > 0 }">
                  {{ stats.takedownCount ?? 0 }}
                </div>
                <div class="creator-stat-card__label">违规下架</div>
              </div>
            </div>
          </template>

          <div class="creator-quick">
            <el-button type="primary" plain :icon="EditPen" class="creator-quick__btn" @click="router.push('/creator/editor')">
              写新文章
            </el-button>
            <el-button plain :icon="Document" class="creator-quick__btn" @click="switchTab('drafts')">查看草稿箱</el-button>
            <el-button plain :icon="MsgBoxIcon" class="creator-quick__btn" @click="router.push('/notifications')">消息通知</el-button>
            <el-button plain :icon="Picture" class="creator-quick__btn" @click="switchTab('media')">素材库</el-button>
          </div>
        </div>

        <!-- 文章管理 -->
        <div v-show="activeTab === 'articles'" class="creator-panel">
          <div class="creator-toolbar">
            <el-select
              v-model="articleQuery.status"
              placeholder="全部状态"
              clearable
              class="creator-toolbar__status"
              @change="searchArticles"
            >
              <el-option
                v-for="(meta, status) in STATUS_MAP"
                :key="status"
                :label="meta.text"
                :value="status"
              />
            </el-select>
            <el-input
              v-model="articleQuery.keyword"
              placeholder="按标题搜索"
              clearable
              class="creator-toolbar__keyword"
              @keyup.enter="searchArticles"
              @clear="searchArticles"
            />
            <el-button type="primary" plain @click="searchArticles">搜索</el-button>
          </div>

          <div v-loading="articleLoading" class="creator-table">
            <el-table :data="articleList" style="width: 100%">
              <el-table-column label="标题" min-width="220">
                <template #default="{ row }">
                  <span class="table-title" @click="editArticle(row)">
                    {{ row.title || '无标题草稿' }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="状态" width="110">
                <template #default="{ row }">
                  <el-tag
                    v-if="STATUS_MAP[row.status]"
                    size="small"
                    :type="STATUS_MAP[row.status].type"
                    effect="light"
                    round
                  >{{ STATUS_MAP[row.status].text }}</el-tag>
                </template>
              </el-table-column>
              <el-table-column label="阅读" width="80">
                <template #default="{ row }">{{ formatCount(row.viewCount) }}</template>
              </el-table-column>
              <el-table-column label="点赞" width="80">
                <template #default="{ row }">{{ formatCount(row.likeCount) }}</template>
              </el-table-column>
              <el-table-column label="评论" width="80">
                <template #default="{ row }">{{ formatCount(row.commentCount) }}</template>
              </el-table-column>
              <el-table-column label="时间" width="150">
                <template #default="{ row }">{{ formatDateTime(row.publishedAt || row.createdAt) }}</template>
              </el-table-column>
              <el-table-column label="操作" width="220" fixed="right">
                <template #default="{ row }">
                  <el-button link type="primary" size="small" @click="editArticle(row)">编辑</el-button>
                  <el-button
                    v-if="row.status === 'DRAFT' || row.status === 'OFFLINE'"
                    link
                    type="success"
                    size="small"
                    @click="onPublish(row)"
                  >{{ row.status === 'OFFLINE' ? '重新发布' : '发布' }}</el-button>
                  <el-button
                    v-if="row.status === 'PUBLISHED'"
                    link
                    type="warning"
                    size="small"
                    @click="onWithdraw(row)"
                  >下架</el-button>
                  <el-button
                    v-if="row.status === 'TAKEDOWN'"
                    link
                    type="danger"
                    size="small"
                    @click="onAppeal(row)"
                  >申诉</el-button>
                  <el-button link type="danger" size="small" @click="onDelete(row)">删除</el-button>
                </template>
              </el-table-column>
              <template #empty>
                <el-empty description="还没有文章，点击右上角「写文章」开始创作" :image-size="72" />
              </template>
            </el-table>
          </div>

          <div class="pager-wrap">
            <el-pagination
              :current-page="articlePage"
              :page-size="PAGE_SIZE"
              :total="articleTotal"
              layout="prev, pager, next, total"
              background
              hide-on-single-page
              @current-change="onArticlePageChange"
            />
          </div>
        </div>

        <!-- 草稿箱 -->
        <div v-show="activeTab === 'drafts'" class="creator-panel">
          <div v-loading="draftLoading" class="creator-table">
            <el-table :data="draftList" style="width: 100%">
              <el-table-column label="标题" min-width="240">
                <template #default="{ row }">
                  <span class="table-title" @click="editArticle(row)">
                    {{ row.title || '无标题草稿' }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column label="摘要" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">{{ row.summary || '-' }}</template>
              </el-table-column>
              <el-table-column label="保存时间" width="160">
                <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
              </el-table-column>
              <el-table-column label="操作" width="170" fixed="right">
                <template #default="{ row }">
                  <el-button link type="primary" size="small" @click="editArticle(row)">继续编辑</el-button>
                  <el-button link type="success" size="small" @click="onPublish(row)">发布</el-button>
                  <el-button link type="danger" size="small" @click="onDelete(row)">删除</el-button>
                </template>
              </el-table-column>
              <template #empty>
                <el-empty description="草稿箱是空的，灵感来了就写两笔吧" :image-size="72" />
              </template>
            </el-table>
          </div>

          <div class="pager-wrap">
            <el-pagination
              :current-page="draftPage"
              :page-size="PAGE_SIZE"
              :total="draftTotal"
              layout="prev, pager, next, total"
              background
              hide-on-single-page
              @current-change="onDraftPageChange"
            />
          </div>
        </div>

        <!-- 我的素材 -->
        <div v-show="activeTab === 'media'" class="creator-panel">
          <div v-loading="mediaLoading" class="media-grid">
            <div v-for="media in mediaList" :key="media.id" class="media-item">
              <div class="media-item__preview">
                <img :src="media.url" :alt="media.originalName" loading="lazy" />
              </div>
              <div class="media-item__name" :title="media.originalName">{{ media.originalName }}</div>
              <div class="media-item__meta">
                {{ formatDateTime(media.createdAt) }} · {{ ((media.size || 0) / 1024).toFixed(0) }} KB
              </div>
              <div class="media-item__actions">
                <el-button link type="primary" size="small" @click="copyMediaUrl(media)">复制链接</el-button>
                <el-button link type="danger" size="small" @click="onDeleteMedia(media)">删除</el-button>
              </div>
            </div>
            <el-empty
              v-if="!mediaLoading && mediaList.length === 0"
              description="暂无素材，在编辑器里上传图片后会出现在这里"
              :image-size="72"
              class="media-empty"
            />
          </div>

          <div class="pager-wrap">
            <el-pagination
              :current-page="mediaPage"
              :page-size="12"
              :total="mediaTotal"
              layout="prev, pager, next, total"
              background
              hide-on-single-page
              @current-change="onMediaPageChange"
            />
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.creator-page {
  --yx-serif: 'Noto Serif SC', 'Source Han Serif SC', 'Songti SC', 'STSong', 'SimSun', Georgia, serif;
  --yx-line: #e8eeec;
  --yx-tint: rgba(8, 126, 112, 0.06);
  max-width: 1100px;
  margin: 0 auto;
}

/* ---- 卷首横幅 ---- */
.creator-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  background:
    radial-gradient(circle at 92% 10%, rgba(8, 126, 112, 0.16), transparent 44%),
    linear-gradient(120deg, rgba(8, 126, 112, 0.1), rgba(8, 126, 112, 0.02)),
    var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 24px 28px;
  margin-bottom: 16px;
}

.creator-hero__title {
  font-family: var(--yx-serif);
  font-size: 26px;
  font-weight: 700;
  margin: 0 0 6px;
  letter-spacing: 2px;
  color: var(--portal-text-primary, #2e3135);
}

.creator-hero__sub {
  font-size: 13px;
  color: var(--portal-text-secondary, #5b5c60);
}

.creator-hero__write {
  flex-shrink: 0;
}

/* ---- Tab + 面板整体卡 ---- */
.creator-tabs-wrap {
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  overflow: hidden;
}

.creator-tabs-wrap :deep(.feed-tabs) {
  border-bottom: 1px solid var(--yx-line);
  border-radius: 14px 14px 0 0;
}

.creator-panel {
  padding: 20px 22px;
}

/* ---- 统计卡 ---- */
.creator-stats-row {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}

.creator-stats-row:last-of-type {
  margin-bottom: 0;
}

.creator-stat-card {
  background: var(--yx-tint);
  border-radius: 12px;
  padding: 16px 12px 14px;
  text-align: center;
  position: relative;
  overflow: hidden;
  transition: transform 0.18s ease;
}

.creator-stat-card::before {
  content: '';
  position: absolute;
  top: 0;
  left: 50%;
  transform: translateX(-50%);
  width: 28px;
  height: 3px;
  border-radius: 0 0 3px 3px;
  background: var(--el-color-primary-light-7);
}

.creator-stat-card:hover {
  transform: translateY(-2px);
}

.creator-stat-card__num {
  font-size: 22px;
  font-weight: 700;
  color: var(--portal-text-primary, #2e3135);
  font-variant-numeric: tabular-nums;
}

.creator-stat-card__num--accent {
  color: var(--el-color-primary);
}

.creator-stat-card__num--danger {
  color: var(--el-color-danger);
}

.creator-stat-card__label {
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
  margin-top: 4px;
}

/* ---- 快捷操作瓷贴 ---- */
.creator-quick {
  margin-top: 16px;
  padding-top: 16px;
  border-top: 1px dashed var(--el-border-color-lighter, #e4e7ed);
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.creator-quick__btn {
  width: 100%;
  margin: 0 !important;
  height: 52px;
  border-radius: 12px;
  justify-content: center;
}

/* ---- 表格 ---- */
.creator-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.creator-toolbar__status {
  width: 150px;
}

.creator-toolbar__keyword {
  width: 240px;
}

.creator-table :deep(.el-table__header th) {
  background: var(--yx-tint);
  color: var(--portal-text-secondary, #5b5c60);
  font-weight: 600;
}

.creator-table :deep(.el-table) {
  --el-table-border-color: var(--yx-line);
}

.table-title {
  cursor: pointer;
  color: var(--portal-text-primary, #2e3135);
  font-weight: 500;
}

.table-title:hover {
  color: var(--el-color-primary);
}

/* ---- 素材库 ---- */
.media-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
  min-height: 160px;
}

.media-empty {
  grid-column: 1 / -1;
}

.media-item {
  border: 1px solid var(--yx-line);
  border-radius: 12px;
  overflow: hidden;
  background: var(--portal-card-bg, #fff);
  transition: box-shadow 0.18s ease, transform 0.18s ease;
}

.media-item:hover {
  box-shadow: 0 6px 18px rgba(15, 46, 42, 0.1);
  transform: translateY(-2px);
}

.media-item__preview {
  width: 100%;
  height: 110px;
  background: var(--yx-tint);
  overflow: hidden;
}

.media-item__preview img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.media-item__name {
  padding: 8px 12px 0;
  font-size: 13px;
  font-weight: 500;
  color: var(--portal-text-primary, #2e3135);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.media-item__meta {
  padding: 2px 12px;
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
}

.media-item__actions {
  padding: 4px 8px 8px;
  display: flex;
  justify-content: flex-end;
}

/* ---- 响应式 ---- */
@media (max-width: 900px) {
  .creator-stats-row {
    grid-template-columns: repeat(6, minmax(0, 1fr));
    gap: 8px;
  }
  .creator-stat-card { grid-column: span 2; padding: 12px 4px; }
  .creator-stat-card:nth-last-child(-n+2) { grid-column: span 3; }

  .creator-quick {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .media-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .creator-toolbar__keyword {
    width: 100%;
  }
}

@media (max-width: 480px) {
  .creator-panel {
    padding: 14px;
  }

  .media-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .creator-quick {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
