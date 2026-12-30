<script setup>
import { ref, computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getPublicProfile } from '@/api/user'
import { getArticleList } from '@/api/article'
import { getUserFavorites, getFollowers, getFollowing } from '@/api/interaction'
import { formatCount } from '@/utils/format'
import { useAuthStore } from '@/stores/auth'
import ArticleCard from '@/components/ArticleCard.vue'
import FollowButton from '@/components/FollowButton.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const PAGE_SIZE = 10

/* ---- 主页资料（公开聚合：基础资料 + 统计 + followed 态） ---- */
const profile = ref(null)
const profileLoading = ref(true)
const notFound = ref(false)

const followed = computed(() => Boolean(profile.value?.followed))
const rawUserId = computed(() => String(route.params.id ?? '').trim())
const isSelf = computed(
  () => auth.isLoggedIn && auth.user?.id != null && String(auth.user.id) === rawUserId.value
)

const userId = computed(() => {
  const n = Number(route.params.id)
  return Number.isInteger(n) && n > 0 ? n : null
})

function sendPrivateMessage() {
  if (!rawUserId.value) return
  router.push({ path: '/messages', query: { peerId: rawUserId.value } })
}

const displayName = computed(
  () => profile.value?.nickname || profile.value?.username || '用户'
)

async function loadProfile() {
  if (!userId.value) {
    notFound.value = true
    profileLoading.value = false
    return
  }
  profileLoading.value = true
  notFound.value = false
  try {
    profile.value = await getPublicProfile(userId.value)
  } catch {
    profile.value = null
    notFound.value = true
  } finally {
    profileLoading.value = false
  }
}

function onFollowChange(f) {
  if (profile.value) profile.value.followed = f
}

/* ---- Tab：articles / favorites / following / followers ---- */
const TABS = [
  { key: 'articles', label: '文章' },
  { key: 'favorites', label: '收藏' },
  { key: 'following', label: '关注' },
  { key: 'followers', label: '粉丝' }
]

const activeTab = computed(() => {
  const t = route.query.tab
  return TABS.some((x) => x.key === t) ? t : 'articles'
})

const activePage = computed(() => {
  const n = Number(route.query.page)
  return Number.isInteger(n) && n > 0 ? n : 1
})

function switchTab(tab) {
  router.push({ query: { tab: tab === 'articles' ? undefined : tab } }).catch(() => {})
}

function onPageChange(p) {
  router
    .push({ query: { ...(activeTab.value !== 'articles' ? { tab: activeTab.value } : {}), ...(p > 1 ? { page: p } : {}) } })
    .catch(() => {})
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

const listLoading = ref(false)
const articleList = ref([])
const userList = ref([])
const listTotal = ref(0)

/** 关注/粉丝列表项的 followed 态点击后本地同步 */
function onListFollowChange(item, f) {
  item.followed = f
}

async function loadTab() {
  if (!userId.value) return
  listLoading.value = true
  try {
    const params = { page: activePage.value, size: PAGE_SIZE }
    let data = null
    if (activeTab.value === 'articles') {
      data = await getArticleList({ ...params, authorId: userId.value })
      articleList.value = data?.list || []
    } else if (activeTab.value === 'favorites') {
      data = await getUserFavorites(userId.value, params)
      articleList.value = data?.list || []
    } else if (activeTab.value === 'following') {
      data = await getFollowing(userId.value, params)
      userList.value = data?.list || []
    } else if (activeTab.value === 'followers') {
      data = await getFollowers(userId.value, params)
      userList.value = data?.list || []
    }
    listTotal.value = Number(data?.total) || 0
  } catch {
    articleList.value = []
    userList.value = []
    listTotal.value = 0
  } finally {
    listLoading.value = false
  }
}

watch(
  () => [userId.value, activeTab.value, activePage.value],
  () => {
    loadProfile()
    loadTab()
  },
  { immediate: true }
)

function goUserPage(id) {
  if (id && Number(id) !== userId.value) router.push(`/user/${id}`)
}

function goSettings() {
  router.push('/me')
}

function goCreator() {
  router.push('/creator')
}

const TAB_EMPTY_HINT = {
  articles: 'TA 还没有发布文章',
  favorites: 'TA 还没有收藏文章',
  following: '还没有关注任何人',
  followers: '还没有粉丝，发布优质文章涨粉吧'
}
</script>

<template>
  <div class="portal-container">
    <div v-loading="profileLoading" class="profile-wrap">
      <template v-if="!profileLoading && profile">
        <!-- 头部资料卡：横幅 + 头像 + 信息 + 统计 -->
        <div class="profile-header">
          <div class="profile-banner"></div>

          <div class="profile-header__body">
            <el-avatar
              :size="84"
              class="profile-avatar"
              :src="profile.avatarUrl || undefined"
            >
              {{ displayName.slice(0, 1).toUpperCase() }}
            </el-avatar>

            <div class="profile-info">
              <div class="profile-name-row">
                <h1 class="profile-name">{{ displayName }}</h1>
                <el-tag v-if="profile.role === 'ADMIN'" size="small" type="danger" effect="plain" round>
                  管理员
                </el-tag>
              </div>
              <div class="profile-username">@{{ profile.username }}</div>
              <div class="profile-bio">{{ profile.bio || 'TA 还没有写简介' }}</div>
            </div>

            <div class="profile-actions">
              <template v-if="isSelf">
                <el-button plain round @click="goSettings">编辑资料</el-button>
                <el-button type="primary" round @click="goCreator">创作者中心</el-button>
              </template>
              <template v-else>
                <FollowButton
                  :target-user-id="userId"
                  :followed="followed"
                  @change="onFollowChange"
                />
                <el-button plain round @click="sendPrivateMessage">发私信</el-button>
              </template>
            </div>
          </div>

          <div class="profile-stats">
            <div class="profile-stat">
              <div class="profile-stat__num">{{ formatCount(profile.totalLikes) }}</div>
              <div class="profile-stat__label">获赞</div>
            </div>
            <div class="profile-stat">
              <div class="profile-stat__num">{{ formatCount(profile.totalViews) }}</div>
              <div class="profile-stat__label">阅读量</div>
            </div>
            <div class="profile-stat profile-stat--link" @click="switchTab('following')">
              <div class="profile-stat__num">{{ formatCount(profile.followingCount) }}</div>
              <div class="profile-stat__label">关注</div>
            </div>
            <div class="profile-stat profile-stat--link" @click="switchTab('followers')">
              <div class="profile-stat__num">{{ formatCount(profile.followerCount) }}</div>
              <div class="profile-stat__label">粉丝</div>
            </div>
          </div>
        </div>

        <!-- Tab 内容 -->
        <div class="profile-tabs-wrap">
          <div class="feed-tabs">
            <div
              v-for="tab in TABS"
              :key="tab.key"
              class="feed-tabs__item"
              :class="{ active: activeTab === tab.key }"
              @click="switchTab(tab.key)"
            >
              {{ tab.label }}
              <span v-if="tab.key === 'articles'">（{{ profile.articleCount ?? 0 }}）</span>
            </div>
          </div>

          <div v-loading="listLoading" class="profile-tab-body">
            <!-- 文章 / 收藏：文章卡片流 -->
            <template v-if="activeTab === 'articles' || activeTab === 'favorites'">
              <div v-if="articleList.length" class="profile-article-list">
                <ArticleCard v-for="item in articleList" :key="item.id" :article="item" />
              </div>
              <el-empty
                v-else-if="!listLoading"
                :description="TAB_EMPTY_HINT[activeTab]"
                :image-size="72"
              />
            </template>

            <!-- 关注 / 粉丝：用户列表 -->
            <template v-else>
              <div v-if="userList.length" class="profile-user-list">
                <div v-for="user in userList" :key="user.userId" class="profile-user-item">
                  <el-avatar
                    :size="44"
                    class="author-avatar"
                    :src="user.avatarUrl || undefined"
                    @click="goUserPage(user.userId)"
                  >
                    {{ (user.nickname || user.username || 'U').slice(0, 1).toUpperCase() }}
                  </el-avatar>
                  <div class="profile-user-item__info" @click="goUserPage(user.userId)">
                    <div class="profile-user-item__name">
                      {{ user.nickname || user.username }}
                    </div>
                    <div class="profile-user-item__bio">{{ user.bio || '暂无简介' }}</div>
                  </div>
                  <FollowButton
                    v-if="auth.isLoggedIn && Number(auth.user?.id) !== Number(user.userId)"
                    :target-user-id="user.userId"
                    :followed="Boolean(user.followed)"
                    size="small"
                    @change="(f) => onListFollowChange(user, f)"
                  />
                  <span v-if="activeTab === 'followers'" class="profile-user-item__time">
                    {{ user.followedAt ? '关注于 ' + String(user.followedAt).slice(0, 10) : '' }}
                  </span>
                </div>
              </div>
              <el-empty
                v-else-if="!listLoading"
                :description="TAB_EMPTY_HINT[activeTab]"
                :image-size="72"
              />
            </template>

            <div class="pager-wrap">
              <el-pagination
                :current-page="activePage"
                :page-size="PAGE_SIZE"
                :total="listTotal"
                layout="prev, pager, next, total"
                background
                hide-on-single-page
                @current-change="onPageChange"
              />
            </div>
          </div>
        </div>
      </template>

      <el-empty v-else-if="!profileLoading && notFound" description="用户不存在或已被注销">
        <el-button type="primary" plain round @click="router.push('/')">返回首页</el-button>
      </el-empty>
    </div>
  </div>
</template>

<style scoped>
.profile-wrap {
  max-width: 1160px;
  margin: auto;
  --yx-line: #e8eeec;
  --yx-tint: rgba(8, 126, 112, 0.06);
  min-height: 320px;
}

/* ---- 头部资料卡 ---- */
.profile-header {
  position: relative;
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 0 28px 20px;
  margin-bottom: 16px;
  overflow: hidden;
}

.profile-banner {
  height: 108px;
  margin: 0 -28px;
  background:
    linear-gradient(90deg, #07352f44, transparent), url('/covers/hike.jpg') center 46% / cover;
}

.profile-header__body {
  display: flex;
  align-items: flex-end;
  gap: 18px;
  margin-top: 12px;
  position: relative;
}

.profile-avatar {
  margin-top: -42px;
  align-self: flex-start;
  flex-shrink: 0;
  border: 4px solid #fff;
  box-shadow: 0 2px 10px rgba(15, 46, 42, 0.1);
  background: var(--el-color-primary-light-8);
  color: var(--el-color-primary);
  font-size: 30px;
}

.profile-info {
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
  padding-bottom: 2px;
}

.profile-name-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.profile-name {
  font-size: 23px;
  font-weight: 700;
  margin: 0;
  color: var(--portal-text-primary, #2e3135);
  overflow-wrap: anywhere;
}

.profile-username {
  font-size: 13px;
  color: var(--portal-text-muted, #8a8f99);
  margin-top: 3px;
}

.profile-bio {
  font-size: 14px;
  color: var(--portal-text-secondary, #5b5c60);
  line-height: 1.6;
  margin-top: 8px;
  max-width: 640px;
}

.profile-actions {
  display: flex;
  gap: 10px;
  flex-shrink: 0;
  padding-bottom: 6px;
}

/* ---- 统计带 ---- */
.profile-stats {
  display: flex;
  gap: 12px;
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px solid var(--yx-line);
}

.profile-stat {
  flex: 1;
  background: var(--yx-tint);
  border-radius: 10px;
  padding: 10px 8px;
  text-align: center;
  cursor: default;
}

.profile-stat--link {
  cursor: pointer;
  transition: background 0.15s ease, transform 0.15s ease;
}

.profile-stat--link:hover {
  background: rgba(8, 126, 112, 0.1);
}

.profile-stat--link:hover .profile-stat__label {
  color: var(--el-color-primary);
}

.profile-stat__num {
  font-size: 18px;
  font-weight: 700;
  color: var(--el-color-primary);
  font-variant-numeric: tabular-nums;
}

.profile-stat__label {
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
  margin-top: 2px;
}

/* ---- Tab 卡 ---- */
.profile-tabs-wrap {
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  overflow: hidden;
}

.profile-tabs-wrap :deep(.feed-tabs) {
  border-bottom: 1px solid var(--yx-line);
  border-radius: 14px 14px 0 0;
}

.profile-tab-body {
  padding: 0 22px 16px;
  min-height: 200px;
}

.profile-article-list :deep(.article-card) {
  padding: 16px 4px;
  border-radius: 0;
  margin-bottom: 0;
}

.profile-article-list :deep(.article-card + .article-card) {
  border-top: 1px solid #f0f4f3;
}

.profile-user-list {
  padding-top: 6px;
}

.profile-user-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 13px 8px;
  border-radius: 10px;
  transition: background 0.15s ease;
}

.profile-user-item:hover {
  background: rgba(8, 126, 112, 0.04);
}

.profile-user-item + .profile-user-item {
  border-top: 1px solid #f0f4f3;
}

.profile-user-item__info {
  flex: 1;
  min-width: 0;
  cursor: pointer;
}

.profile-user-item__name {
  font-size: 15px;
  font-weight: 600;
  color: var(--portal-text-primary, #2e3135);
}

.profile-user-item__info:hover .profile-user-item__name {
  color: var(--el-color-primary);
}

.profile-user-item__bio {
  font-size: 13px;
  color: var(--portal-text-muted, #8a8f99);
  margin-top: 2px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.profile-user-item__time {
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
  flex-shrink: 0;
}

/* ---- 响应式 ---- */
@media (max-width: 768px) {
  .profile-header {
    padding: 0 18px 16px;
  }

  .profile-banner {
    margin: 0 -18px;
    height: 72px;
  }

  .profile-header__body {
    flex-wrap: wrap;
    align-items: flex-start;
  }

  .profile-info { flex-basis: calc(100% - 105px); overflow-wrap: anywhere; }

  .profile-actions {
    padding-bottom: 0;
  }

  .profile-stats {
    flex-wrap: wrap;
    gap: 8px;
  }

  .profile-stat {
    flex: 1 1 40%;
  }

  .profile-tab-body {
    padding: 0 12px 12px;
  }

  .profile-user-item__time {
    display: none;
  }
}
</style>
