<script setup>
import { useRouter } from 'vue-router'
import { View, Star, ChatDotRound, Pointer } from '@element-plus/icons-vue'
import { formatDate, formatCount } from '@/utils/format'

/**
 * 信息流文章卡片（掘金风）：作者条（头像/昵称可点进主页）+ 标题 + 摘要 + 数据行（阅读/点赞/收藏/评论）。
 * 可选封面缩略图；作者信息缺失时回退占位首字。
 */
const props = defineProps({
  article: { type: Object, required: true },
  /** 创作者中心等管理场景隐藏数据行、显示状态标签 */
  showStatus: { type: Boolean, default: false }
})

const router = useRouter()

const STATUS_MAP = {
  DRAFT: { text: '草稿', type: 'info' },
  PUBLISHED: { text: '已发布', type: 'success' },
  OFFLINE: { text: '已下架', type: 'warning' },
  TAKEDOWN: { text: '违规下架', type: 'danger' },
  PENDING_REVIEW: { text: '待复审', type: 'warning' }
}

function displayName() {
  return props.article.authorNickname || props.article.authorName || '佚名'
}

function goDetail() {
  router.push(`/article/${props.article.id}`)
}

function goAuthor() {
  if (props.article.authorId) router.push(`/user/${props.article.authorId}`)
}
</script>

<template>
  <div class="article-card" @click="goDetail">
    <div class="article-card__main">
      <div class="article-card__body">
        <div class="article-card__author-row">
          <el-avatar
            :size="24"
            class="author-avatar"
            :src="article.authorAvatar || undefined"
            @click.stop="goAuthor"
          >
            {{ displayName().slice(0, 1).toUpperCase() }}
          </el-avatar>
          <span class="author-name" @click.stop="goAuthor">{{ displayName() }}</span>
          <span class="author-split">·</span>
          <span class="meta-text">{{ formatDate(article.publishedAt || article.createdAt) }}</span>
          <el-tag
            v-if="article.categoryName"
            size="small"
            effect="plain"
            class="card-category"
            @click.stop="router.push({ path: '/', query: { categoryId: article.categoryId } })"
          >{{ article.categoryName }}</el-tag>
          <el-tag
            v-if="showStatus && STATUS_MAP[article.status]"
            size="small"
            :type="STATUS_MAP[article.status].type"
            effect="light"
          >{{ STATUS_MAP[article.status].text }}</el-tag>
        </div>

        <h3 class="card-title"><RouterLink :to="'/article/' + article.id" @click.stop>{{ article.title }}</RouterLink></h3>
        <p v-if="article.summary" class="card-summary">{{ article.summary }}</p>

        <div class="card-stats">
          <span class="stat-item"><el-icon><View /></el-icon>{{ formatCount(article.viewCount) }}</span>
          <span class="stat-item"><el-icon><Pointer /></el-icon>{{ formatCount(article.likeCount) }}</span>
          <span class="stat-item"><el-icon><Star /></el-icon>{{ formatCount(article.favoriteCount) }}</span>
          <span class="stat-item"><el-icon><ChatDotRound /></el-icon>{{ formatCount(article.commentCount) }}</span>
          <el-tag
            v-for="tag in (article.tags || []).slice(0, 3)"
            :key="tag"
            size="small"
            type="info"
            effect="plain"
            class="card-tag"
            @click.stop="router.push({ path: '/', query: { tag } })"
          ># {{ tag }}</el-tag>
        </div>
      </div>

      <div v-if="article.coverUrl" class="card-cover">
        <img :src="article.coverUrl" :alt="article.title" loading="lazy" />
      </div>
    </div>
  </div>
</template>

<style scoped>
.article-card {
  background: #fff;
  border-radius: var(--portal-radius);
  padding: 18px 20px;
  margin-bottom: 12px;
  cursor: pointer;
  transition: box-shadow 0.2s;
}

.article-card:hover {
  box-shadow: var(--el-box-shadow-light);
}

.article-card:hover .card-title {
  color: var(--el-color-primary);
}

.article-card__main {
  display: flex;
  gap: 22px;
}

.article-card__body {
  flex: 1;
  min-width: 0;
}

.article-card__author-row {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 8px;
  font-size: 13px;
  color: var(--portal-text-muted);
}

.author-avatar {
  cursor: pointer;
  flex-shrink: 0;
  background: var(--el-color-primary-light-8);
  color: var(--el-color-primary);
  font-size: 12px;
}

.author-name {
  color: var(--portal-text-secondary);
  cursor: pointer;
}

.author-name:hover {
  color: var(--el-color-primary);
}

.author-split {
  color: var(--el-border-color);
}

.card-category {
  cursor: pointer;
}

.card-title {
  font-size: clamp(18px,1.42vw,22px);
  font-weight: 600;
  margin: 0 0 6px;
  line-height: 1.4;
  color: var(--portal-text-primary);
  transition: color 0.15s;
}

.card-summary {
  font-size: 14px;
  color: var(--portal-text-secondary);
  line-height: 1.7;
  margin: 0 0 10px;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.card-stats {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  font-size: 13px;
  color: var(--portal-text-muted);
}

.stat-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.stat-item .el-icon {
  font-size: 14px;
}

.card-tag {
  cursor: pointer;
}

.card-cover {
  width: 25%;
  order: -1;
  align-self: center;
  aspect-ratio: 1.56;
  flex-shrink: 0;
  border-radius: 6px;
  overflow: hidden;
  background: var(--el-fill-color-light);
}

.card-cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}
.card-title a { color: inherit; text-decoration: none; overflow-wrap: anywhere; }
.author-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.meta-text { white-space: nowrap; }
.card-category { max-width: 110px; overflow: hidden; }
.card-summary,.card-tag { overflow-wrap: anywhere; }
.stream .article-card { padding: 22px 0; margin: 0; border-radius: 0; box-shadow: none; }
.stream .article-card + .article-card { border-top: 1px solid #e8eeec; }
@media (max-width: 740px) {
  .article-card__main { gap: 12px; }
  .card-cover { width: 30%; aspect-ratio: 1; order: 1; }
  .card-title { font-size: 16px; }
  .card-summary,.card-tag,.card-category { display: none; }
  .card-stats { gap: 10px; font-size: 12px; }
  .article-card__author-row { font-size: 12px; gap: 4px; }
  .stream .article-card { padding: 16px 0; }
}
</style>
