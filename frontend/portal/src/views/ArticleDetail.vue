<script setup>
import { ref, computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  Pointer,
  Star,
  ChatDotRound,
  Warning,
  View,
  Clock
} from '@element-plus/icons-vue'
import { getArticleDetail } from '@/api/article'
import { getCommentTree, postComment } from '@/api/comment'
import {
  getInteractionStatus,
  likeArticle,
  unlikeArticle,
  favoriteArticle,
  unfavoriteArticle
} from '@/api/interaction'
import { getPublicProfile } from '@/api/user'
import { renderMarkdown } from '@/utils/markdown'
import { formatDateTime, formatCount } from '@/utils/format'
import { useAuthStore } from '@/stores/auth'
import CommentItem from '@/components/CommentItem.vue'
import FollowButton from '@/components/FollowButton.vue'
import ReportDialog from '@/components/ReportDialog.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const loading = ref(true)
const notFound = ref(false)
const article = ref(null)

const html = computed(() => renderMarkdown(article.value?.content))

const displayName = computed(
  () =>
    article.value?.authorNickname ||
    authorProfile.value?.nickname ||
    article.value?.authorName ||
    '佚名'
)

const authorAvatar = computed(
  () => article.value?.authorAvatar || authorProfile.value?.avatarUrl || undefined
)

/* ---- 互动态（优先用详情返回的 liked/favorited，操作后以 InteractionStatusDTO 同步） ---- */
const liked = ref(false)
const favorited = ref(false)
const likeCount = ref(0)
const favoriteCount = ref(0)

/** 仅 PUBLISHED 文章开放互动与评论写入（草稿/下架/违规下架/申诉复审中一律关闭） */
const isPublished = computed(() => article.value?.status === 'PUBLISHED')

/** 非发布态提示文案：说明当前状态与互动关闭原因 */
const interactionClosedHint = computed(() => {
  const map = {
    DRAFT: '这是草稿，尚未发布；发布后读者才能点赞、收藏与评论',
    OFFLINE: '文章已由作者自主下架，点赞、收藏与评论暂不可用',
    TAKEDOWN: '文章因违规被下架，点赞、收藏与评论暂不可用',
    PENDING_REVIEW: '文章整改申诉复审中，复审通过前互动与评论暂不可用'
  }
  return map[article.value?.status] || '文章未处于发布状态，互动与评论已关闭'
})

/** 非 PUBLISHED 状态下拦截互动与评论写入（配合后端 P1-5 拦截，防 IDOR） */
function guardInteraction() {
  if (isPublished.value) return true
  ElMessage.warning(interactionClosedHint.value)
  return false
}

function applyStatus(dto) {
  if (!dto) return
  liked.value = Boolean(dto.liked)
  favorited.value = Boolean(dto.favorited)
  likeCount.value = Number(dto.likeCount) || 0
  favoriteCount.value = Number(dto.favoriteCount) || 0
}

async function loadStatus() {
  const seq = loadSeq
  try {
    const result = await getInteractionStatus(route.params.id)
    if (seq === loadSeq) applyStatus(result)
  } catch {
    /* 游客/接口失败时保留详情返回的初始值 */
  }
}

async function toggleLike() {
  if (!guardInteraction()) return
  if (!auth.isLoggedIn) {
    ElMessage.warning('登录后即可点赞')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  try {
    applyStatus(liked.value ? await unlikeArticle(article.value.id) : await likeArticle(article.value.id))
  } catch {
    /* 拦截器已提示 */
  }
}

async function toggleFavorite() {
  if (!guardInteraction()) return
  if (!auth.isLoggedIn) {
    ElMessage.warning('登录后即可收藏')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  try {
    applyStatus(
      favorited.value
        ? await unfavoriteArticle(article.value.id)
        : await favoriteArticle(article.value.id)
    )
    ElMessage.success(favorited.value ? '已加入收藏' : '已取消收藏')
  } catch {
    /* 拦截器已提示 */
  }
}

/* ---- 右侧作者名片（公开主页聚合接口，含 bio/统计/followed） ---- */
const authorProfile = ref(null)
const authorFollowed = ref(false)
let loadSeq = 0

async function loadAuthorProfile(authorId, seq) {
  authorProfile.value = null
  try {
    const profile = await getPublicProfile(authorId)
    if (seq !== loadSeq) return
    authorProfile.value = profile
    authorFollowed.value = Boolean(profile?.followed)
  } catch {
    if (seq !== loadSeq) return
    authorProfile.value = null
    authorFollowed.value = Boolean(article.value?.followedAuthor)
  }
}

function onAuthorFollowChange(followed) {
  authorFollowed.value = followed
}

/* ---- 举报文章 ---- */
const reportVisible = ref(false)

function openReport() {
  if (!guardInteraction()) return
  if (!auth.isLoggedIn) {
    ElMessage.warning('登录后即可提交举报')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  reportVisible.value = true
}

/* ---- 评论树 ---- */
const COMMENT_PAGE_SIZE = 10

const commentLoading = ref(false)
const comments = ref([])
const commentTotal = ref(0)
const commentPage = ref(1)

async function loadComments() {
  if (!isPublished.value) return
  const seq = loadSeq
  commentLoading.value = true
  try {
    const data = await getCommentTree(route.params.id, {
      page: commentPage.value,
      size: COMMENT_PAGE_SIZE
    })
    if (seq !== loadSeq) return
    comments.value = data?.list || []
    commentTotal.value = Number(data?.total) || 0
  } catch {
    if (seq !== loadSeq) return
    comments.value = []
    commentTotal.value = 0
  } finally {
    if (seq === loadSeq) commentLoading.value = false
  }
}

function onCommentPageChange(p) {
  commentPage.value = p
  loadComments()
}

function onCommentDeleted() {
  loadComments()
}

/* ---- 发表 / 回复（直接 APPROVED 展示） ---- */
const commentAnchor = ref(null)
const replyTo = ref(null)
const content = ref('')
const submitting = ref(false)

function startReply(comment) {
  if (!guardInteraction()) return
  if (!auth.isLoggedIn) {
    ElMessage.warning('登录后即可参与评论')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  replyTo.value = comment
  content.value = ''
  commentAnchor.value?.scrollIntoView?.({ behavior: 'smooth', block: 'center' })
}

function cancelReply() {
  replyTo.value = null
}

const replyTargetName = computed(
  () => replyTo.value?.nickname || replyTo.value?.username || '匿名用户'
)

/**
 * 二级树：回复顶层评论 parentId=其 id；回复楼中楼 parentId=其父 id，
 * replyToUserId 始终为被回复人，展示时以「回复 @昵称」标注。
 */
function buildReplyPayload() {
  const target = replyTo.value
  const payload = { articleId: article.value.id, content: content.value.trim() }
  if (target) {
    payload.parentId = target.parentId || target.id
    payload.replyToUserId = target.userId
  }
  return payload
}

async function submitComment() {
  if (!guardInteraction()) return
  const text = content.value.trim()
  if (!text) {
    ElMessage.warning('请输入评论内容')
    return
  }
  if (text.length > 1000) {
    ElMessage.warning('评论最多 1000 字')
    return
  }
  submitting.value = true
  try {
    await postComment(buildReplyPayload())
    ElMessage.success(replyTo.value ? '回复成功' : '评论发表成功')
    content.value = ''
    cancelReply()
    commentPage.value = 1
    loadComments()
  } catch {
    /* 拦截器已提示 */
  } finally {
    submitting.value = false
  }
}

function gotoComments() {
  commentAnchor.value?.scrollIntoView?.({ behavior: 'smooth', block: 'start' })
}

const isAuthorSelf = computed(
  () =>
    auth.isLoggedIn &&
    auth.user?.id != null &&
    article.value?.authorId != null &&
    String(auth.user.id) === String(article.value.authorId)
)

function goAuthorPage() {
  if (article.value?.authorId) router.push(`/user/${article.value.authorId}`)
}

function sendMessageToAuthor() {
  if (!article.value?.authorId) return
  router.push({ path: '/messages', query: { peerId: String(article.value.authorId) } })
}

/* ---- 加载与路由切换 ---- */
async function load() {
  const seq = ++loadSeq
  loading.value = true
  notFound.value = false
  article.value = null
  comments.value = []
  commentTotal.value = 0
  commentLoading.value = false
  authorProfile.value = null
  authorFollowed.value = false
  try {
    const data = await getArticleDetail(route.params.id)
    if (seq !== loadSeq) return
    article.value = data
    liked.value = Boolean(data?.liked)
    favorited.value = Boolean(data?.favorited)
    likeCount.value = Number(data?.likeCount) || 0
    favoriteCount.value = Number(data?.favoriteCount) || 0
    authorFollowed.value = Boolean(data?.followedAuthor)
    if (data?.authorId) {
      loadAuthorProfile(data.authorId, seq)
    }
    if (isPublished.value) {
      loadStatus()
      loadComments()
    }
  } catch {
    if (seq !== loadSeq) return
    article.value = null
    notFound.value = true
  } finally {
    if (seq === loadSeq) {
      loading.value = false
    }
  }
}

watch(
  () => route.params.id,
  () => {
    if (route.name === 'article-detail') {
      commentPage.value = 1
      cancelReply()
      load()
    }
  },
  { immediate: true }
)
</script>

<template>
  <div class="portal-container">
    <div v-loading="loading" class="article-detail-wrap">
      <template v-if="!loading && article">
        <div class="detail-layout">
          <!-- 左侧悬浮互动条（非 PUBLISHED 状态隐藏点赞/收藏/举报入口） -->
          <div class="action-bar-col">
            <div class="action-bar">
              <button
                v-if="isPublished"
                class="action-bar__btn"
                :class="{ 'is-liked': liked }"
                :title="liked ? '取消点赞' : '点赞'"
                @click="toggleLike"
              >
                <el-icon><Pointer /></el-icon>
                <span class="action-count">{{ formatCount(likeCount) }}</span>
              </button>
              <button
                v-if="isPublished"
                class="action-bar__btn"
                :class="{ 'is-favorited': favorited }"
                :title="favorited ? '取消收藏' : '收藏'"
                @click="toggleFavorite"
              >
                <el-icon><Star /></el-icon>
                <span class="action-count">{{ formatCount(favoriteCount) }}</span>
              </button>
              <button class="action-bar__btn" title="查看评论" @click="gotoComments">
                <el-icon><ChatDotRound /></el-icon>
              </button>
              <button v-if="isPublished" class="action-bar__btn" title="举报" @click="openReport">
                <el-icon><Warning /></el-icon>
              </button>
            </div>
          </div>

          <!-- 正文 -->
          <div class="detail-main">
            <article class="article-detail">
              <!-- 违规下架原因高亮（作者本人/管理员可见非公开文章时展示） -->
              <el-alert
                v-if="article.status === 'TAKEDOWN'"
                class="takedown-alert"
                type="error"
                :closable="false"
                show-icon
              >
                <template #title>
                  该文章因违规已被下架，当前仅你与管理员可见
                </template>
                <div class="takedown-reason">
                  下架原因：{{ article.takedownReason || '未填写' }}
                  <template v-if="article.takedownAt">
                    （{{ formatDateTime(article.takedownAt) }}）
                  </template>
                  。请前往
                  <RouterLink to="/creator">创作者中心</RouterLink>
                  修改内容后提交整改申诉。
                </div>
              </el-alert>
              <el-alert
                v-else-if="article.status === 'OFFLINE'"
                class="takedown-alert"
                type="warning"
                :closable="false"
                show-icon
                title="该文章已被作者自主下架，当前仅你与管理员可见"
              />
              <el-alert
                v-else-if="article.status === 'PENDING_REVIEW'"
                class="takedown-alert"
                type="warning"
                :closable="false"
                show-icon
                title="整改申诉已提交，等待管理员复审，复审通过后将恢复展示"
              />
              <el-alert
                v-else-if="article.status === 'DRAFT'"
                class="takedown-alert"
                type="info"
                :closable="false"
                show-icon
                title="这是草稿，尚未发布，仅你自己可见"
              />

              <h1 class="detail-title">{{ article.title }}</h1>

              <div class="detail-meta">
                <span class="detail-author-line" @click="goAuthorPage">
                  <el-avatar :size="24" :src="authorAvatar">
                    {{ displayName.slice(0, 1).toUpperCase() }}
                  </el-avatar>
                  {{ displayName }}
                </span>
                <span class="meta-divider"></span>
                <span class="meta-item"><el-icon><Clock /></el-icon>{{ formatDateTime(article.publishedAt || article.createdAt) }}</span>
                <span class="meta-item"><el-icon><View /></el-icon>{{ formatCount(article.viewCount) }} 次阅读</span>
                <el-tag v-if="article.categoryName" size="small" effect="plain" class="detail-category">
                  {{ article.categoryName }}
                </el-tag>
              </div>

              <img
                v-if="article.coverUrl"
                class="detail-cover"
                :src="article.coverUrl"
                :alt="article.title"
              />

              <!-- markdown-it html:false 渲染，原文 HTML 一律转义，代码块 highlight.js 高亮 -->
              <div class="markdown-body" v-html="html"></div>

              <div v-if="(article.tags || []).length" class="detail-tags">
                <span class="detail-tags__label">标签</span>
                <el-tag
                  v-for="tag in article.tags"
                  :key="tag"
                  size="small"
                  effect="plain"
                  class="detail-tag"
                >
                  # {{ tag }}
                </el-tag>
              </div>
            </article>

            <!-- 评论区 -->
            <section ref="commentAnchor" class="comment-section">
              <h3 class="comment-section__title">
                <span class="comment-section__bar"></span>
                评论
                <span v-if="isPublished" class="comment-section__count">{{ commentTotal }}</span>
              </h3>

              <!-- 未登录引导 -->
              <div v-if="isPublished && !auth.isLoggedIn" class="comment-login-hint">
                <span>登录后即可发表评论、回复与举报~</span>
                <span class="comment-login-hint__btns">
                  <RouterLink :to="{ path: '/login', query: { redirect: route.fullPath } }">
                    <el-button type="primary" size="small" round>去登录</el-button>
                  </RouterLink>
                  <RouterLink :to="{ path: '/register', query: { redirect: route.fullPath } }">
                    <el-button size="small" round plain>注册</el-button>
                  </RouterLink>
                </span>
              </div>

              <!-- 非 PUBLISHED 状态：不开放评论写入，给出状态提示 -->
              <div v-else-if="!isPublished" class="comment-closed-hint">
                <el-icon><Warning /></el-icon>
                <span>{{ interactionClosedHint }}</span>
              </div>

              <!-- 发表 / 回复 -->
              <div v-else class="comment-editor">
                <div v-if="replyTo" class="reply-banner">
                  回复 @{{ replyTargetName }}：
                  <el-button link size="small" type="info" @click="cancelReply">取消回复</el-button>
                </div>
                <el-input
                  v-model="content"
                  type="textarea"
                  :rows="4"
                  maxlength="1000"
                  show-word-limit
                  :placeholder="replyTo ? `回复 @${replyTargetName}...` : '写下你的评论...'"
                />
                <div class="comment-editor__actions">
                  <el-button type="primary" round :loading="submitting" @click="submitComment">
                    {{ replyTo ? '发表回复' : '发表评论' }}
                  </el-button>
                </div>
              </div>

              <!-- 评论树 -->
              <div v-if="isPublished" v-loading="commentLoading" class="comment-list">
                <template v-if="comments.length">
                  <CommentItem
                    v-for="node in comments"
                    :key="node.id"
                    :comment="node"
                    :active-reply-id="replyTo?.id ?? null"
                    @reply="startReply"
                    @deleted="onCommentDeleted"
                  />
                </template>
                <el-empty
                  v-else-if="!commentLoading"
                  description="还没有评论，来抢沙发吧"
                  :image-size="72"
                />
              </div>

              <div v-if="isPublished" class="pager-wrap">
                <el-pagination
                  :current-page="commentPage"
                  :page-size="COMMENT_PAGE_SIZE"
                  :total="commentTotal"
                  layout="prev, pager, next"
                  background
                  small
                  hide-on-single-page
                  @current-change="onCommentPageChange"
                />
              </div>
            </section>
          </div>

          <!-- 右侧作者名片 -->
          <aside class="detail-aside">
            <div class="author-card">
              <div class="author-card__top">
                <el-avatar
                  :size="48"
                  class="author-avatar"
                  :src="authorAvatar"
                  @click="goAuthorPage"
                >
                  {{ displayName.slice(0, 1).toUpperCase() }}
                </el-avatar>
                <div class="author-card__id">
                  <div class="author-card__name" @click="goAuthorPage">{{ displayName }}</div>
                  <div class="author-card__title">
                    {{ authorProfile?.articleCount ?? 0 }} 篇文章 ·
                    {{ formatCount(authorProfile?.followerCount) }} 粉丝
                  </div>
                </div>
              </div>

              <div class="author-card__bio">
                {{ authorProfile?.bio || '这位作者还没有写简介' }}
              </div>

              <div class="author-card__stats">
                <div class="author-card__stat">
                  <strong>{{ formatCount(authorProfile?.totalLikes) }}</strong>
                  <span>获赞</span>
                </div>
                <div class="author-card__stat">
                  <strong>{{ formatCount(authorProfile?.totalViews) }}</strong>
                  <span>阅读</span>
                </div>
              </div>

              <div class="author-card__actions">
                <FollowButton
                  v-if="article.authorId"
                  :target-user-id="article.authorId"
                  :followed="authorFollowed"
                  class="author-card__follow"
                  @change="onAuthorFollowChange"
                />
                <el-button
                  v-if="article.authorId && !isAuthorSelf"
                  plain
                  round
                  class="author-card__dm"
                  @click="sendMessageToAuthor"
                >发私信</el-button>
                <el-button plain round class="author-card__home" @click="goAuthorPage">进主页</el-button>
              </div>
            </div>
          </aside>
        </div>
      </template>

      <el-empty v-else-if="!loading && notFound" description="文章不存在或尚未发布">
        <el-button type="primary" plain round @click="$router.push('/')">返回首页</el-button>
      </el-empty>
    </div>

    <ReportDialog
      v-model="reportVisible"
      target-type="ARTICLE"
      :target-id="article?.id"
      :target-label="article?.title"
    />
  </div>
</template>

<style scoped>
.article-detail-wrap {
  max-width: 1190px;
  margin: auto;
  --yx-serif: 'Noto Serif SC', 'Source Han Serif SC', 'Songti SC', 'STSong', 'SimSun', Georgia, serif;
  --yx-line: #e8eeec;
  --yx-tint: rgba(8, 126, 112, 0.06);
  min-height: 320px;
}

.takedown-reason {
  font-size: 13px;
  line-height: 1.7;
}

.takedown-reason a {
  color: var(--el-color-primary);
}

.action-bar-col {
  flex-shrink: 0;
}

/* ---- 左侧悬浮互动条 ---- */
.action-bar {
  position: sticky;
  top: 84px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.action-bar__btn {
  width: 46px;
  height: 46px;
  border-radius: 50%;
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 1px;
  cursor: pointer;
  color: var(--portal-text-secondary, #5b5c60);
  box-shadow: 0 1px 4px rgba(15, 46, 42, 0.06);
  transition: all 0.18s ease;
  font-size: 19px;
}

.action-bar__btn .action-count {
  font-size: 10px;
  line-height: 1;
}

.action-bar__btn:hover {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary-light-7);
  background: var(--yx-tint);
  box-shadow: 0 3px 10px rgba(8, 126, 112, 0.18);
  transform: translateY(-1px);
}

.action-bar__btn.is-liked {
  color: var(--el-color-danger);
  border-color: var(--el-color-danger-light-7);
  background: var(--el-color-danger-light-9);
}

.action-bar__btn.is-favorited {
  color: var(--el-color-warning);
  border-color: var(--el-color-warning-light-7);
  background: var(--el-color-warning-light-9);
}

/* ---- 正文卡 ---- */
.article-detail {
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 30px 34px 26px;
}

.detail-title {
  font-family: var(--yx-serif);
  font-size: 30px;
  font-weight: 700;
  margin: 0 0 16px;
  line-height: 1.42;
  color: var(--portal-text-primary, #2e3135);
  overflow-wrap: anywhere;
}

.detail-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  color: var(--portal-text-muted, #8a8f99);
  font-size: 13px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--yx-line);
  margin-bottom: 22px;
}

.detail-meta .meta-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.meta-divider {
  width: 1px;
  height: 12px;
  background: var(--yx-line);
}

.detail-author-line {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  cursor: pointer;
  color: var(--portal-text-secondary, #5b5c60);
  font-weight: 500;
}

.detail-author-line:hover {
  color: var(--el-color-primary);
}

.detail-category {
  border-radius: 999px;
  padding-left: 10px;
  padding-right: 10px;
}

.detail-cover {
  width: 100%;
  max-height: 420px;
  object-fit: cover;
  border-radius: 12px;
  margin-bottom: 22px;
  display: block;
}

.detail-tags {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 26px;
  padding-top: 16px;
  border-top: 1px dashed var(--el-border-color-lighter, #e4e7ed);
}

.detail-tags__label {
  font-size: 13px;
  color: var(--portal-text-muted, #8a8f99);
}

.detail-tag {
  border-radius: 999px;
}

/* ---- 评论区 ---- */
.comment-section {
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 20px 26px 18px;
  margin-top: 18px;
}

.comment-section__title {
  font-size: 17px;
  font-weight: 700;
  margin: 0 0 16px;
  display: flex;
  align-items: center;
  gap: 10px;
}

.comment-section__bar {
  width: 4px;
  height: 16px;
  border-radius: 2px;
  background: var(--el-color-primary);
}

.comment-section__count {
  font-weight: 500;
  color: var(--el-color-primary);
  background: var(--yx-tint);
  font-size: 12px;
  line-height: 1;
  padding: 4px 10px;
  border-radius: 999px;
}

.comment-login-hint {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 14px 18px;
  background: var(--yx-tint);
  border: 1px dashed var(--el-color-primary-light-7, #bcd9ff);
  border-radius: 12px;
  color: var(--portal-text-secondary, #5b5c60);
  font-size: 14px;
  margin-bottom: 10px;
}

.comment-login-hint__btns {
  display: inline-flex;
  gap: 10px;
}

/* 非 PUBLISHED 状态的评论关闭提示 */
.comment-closed-hint {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 14px 18px;
  background: var(--yx-tint);
  border: 1px dashed var(--yx-line);
  border-radius: 12px;
  color: var(--portal-text-secondary, #5b5c60);
  font-size: 14px;
  margin-bottom: 10px;
}

.comment-closed-hint .el-icon {
  color: var(--el-color-warning);
  flex-shrink: 0;
}

.comment-editor {
  margin-bottom: 10px;
}

.reply-banner {
  margin-bottom: 8px;
  font-size: 13px;
  color: var(--el-color-primary);
}

.comment-editor__actions {
  margin-top: 10px;
  display: flex;
  justify-content: flex-end;
}

.comment-list {
  min-height: 80px;
  margin-top: 8px;
}

/* ---- 右侧作者名片 ---- */
.author-card {
  position: sticky;
  top: 84px;
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 20px 18px 18px;
  overflow: hidden;
}

.author-card::before {
  content: '';
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 52px;
  background: linear-gradient(135deg, rgba(8, 126, 112, 0.12), rgba(8, 126, 112, 0.02));
}

.author-card__top {
  position: relative;
  display: flex;
  align-items: center;
  gap: 12px;
}

.author-card__id {
  min-width: 0;
}

.author-card__name {
  font-size: 16px;
  font-weight: 700;
  color: var(--portal-text-primary, #2e3135);
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.author-card__name:hover {
  color: var(--el-color-primary);
}

.author-card__title {
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
  margin-top: 3px;
}

.author-card__bio {
  font-size: 13px;
  color: var(--portal-text-secondary, #5b5c60);
  line-height: 1.7;
  margin: 14px 0;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--yx-line);
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.author-card__stats {
  display: flex;
  gap: 10px;
}

.author-card__stat {
  flex: 1;
  background: var(--yx-tint);
  border-radius: 10px;
  padding: 10px 8px;
  text-align: center;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.author-card__stat strong {
  font-size: 16px;
  font-weight: 700;
  color: var(--el-color-primary);
}

.author-card__stat span {
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
}

.author-card__actions {
  margin-top: 14px;
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.author-card__actions :deep(.el-button) {
  flex: 1 1 calc(50% - 4px);
  margin-left: 0;
  min-width: 0;
}

.author-card__home {
  flex: 1 1 100%;
}

/* ---- 响应式：全局 900px 断点折叠三栏；互动条转横排保证交互可达 ---- */
@media (max-width: 900px) {
  .action-bar-col {
    width: 100%;
  }

  .action-bar {
    position: static;
    flex-direction: row;
    justify-content: center;
    gap: 12px;
    margin-bottom: 14px;
  }

  .action-bar__btn {
    width: 44px;
    height: 44px;
  }

  .author-card {
    position: static;
  }
}

@media (max-width: 640px) {
  .article-detail {
    padding: 22px 18px 20px;
    border-radius: 12px;
  }

  .detail-meta { gap: 7px; }
  .detail-title {
    font-size: 24px;
  }

  .comment-section {
    padding: 16px 14px 14px;
  }
}
</style>
