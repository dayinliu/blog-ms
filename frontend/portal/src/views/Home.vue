<script setup>
import { ref, computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowLeft, ArrowRight, StarFilled, CollectionTag, TrendCharts, UserFilled } from '@element-plus/icons-vue'
import { getArticleList, getCategoryList, getHotTags, getHotAuthors } from '@/api/article'
import { getFollowingFeed } from '@/api/creator'
import ArticleCard from '@/components/ArticleCard.vue'
import FollowButton from '@/components/FollowButton.vue'
import { useAuthStore } from '@/stores/auth'
import { formatCount } from '@/utils/format'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const PAGE_SIZE = 10

/* ---- 筛选与 Tab 状态全部落在 URL query，可分享/回退 ---- */
const activeSort = computed(() => {
  const s = route.query.sort
  return s === 'hot' || s === 'following' ? s : 'latest'
})

const activeCategoryId = computed(() => {
  const n = Number(route.query.categoryId)
  return Number.isInteger(n) && n > 0 ? n : null
})
const activeTag = computed(() => (typeof route.query.tag === 'string' && route.query.tag) || '')
const activeKeyword = computed(
  () => (typeof route.query.keyword === 'string' && route.query.keyword) || ''
)
const activePage = computed(() => {
  const n = Number(route.query.page)
  return Number.isInteger(n) && n > 0 ? n : 1
})

const activeCategoryName = computed(
  () => categories.value.find((c) => Number(c.id) === activeCategoryId.value)?.name || ''
)

/* 分类导航 */
const categories = ref([])

async function loadCategories() {
  try {
    categories.value = (await getCategoryList()) || []
  } catch {
    categories.value = []
  }
}

function selectCategory(id) {
  applyFilter({ categoryId: id || undefined, page: undefined })
}

/* 信息流 */
const loading = ref(false)
const articles = ref([])
const total = ref(0)

const SORT_LABEL = { latest: '最新', hot: '热门', following: '关注' }

function switchSort(sort) {
  if (sort === 'following' && !auth.isLoggedIn) {
    ElMessage.warning('登录后即可查看关注作者的最新动态')
    router.push({ path: '/login', query: { redirect: '/?sort=following' } })
    return
  }
  applyFilter({ sort, page: undefined })
}

function applyFilter(patch = {}) {
  const next = { ...buildQuery(), ...patch }
  router.push({ query: next }).catch(() => {
    /* 重复导航静默忽略 */
  })
}

function buildQuery(overrides = {}) {
  const q = {}
  const sort = overrides.sort ?? activeSort.value
  const categoryId = overrides.categoryId ?? activeCategoryId.value
  const tag = overrides.tag ?? activeTag.value
  const keyword = overrides.keyword ?? activeKeyword.value
  const page = overrides.page ?? activePage.value
  if (sort && sort !== 'latest') q.sort = sort
  if (categoryId) q.categoryId = categoryId
  if (tag) q.tag = tag
  if (keyword) q.keyword = keyword
  if (page > 1) q.page = page
  return q
}

function selectTag(tag) {
  applyFilter({ tag: tag || undefined, page: undefined })
}

function resetFilters() {
  router.push({ query: { ...(activeSort.value !== 'latest' ? { sort: activeSort.value } : {}) } })
}

function onPageChange(p) {
  applyFilter({ page: p > 1 ? p : undefined })
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

let requestId = 0
const slide = ref(0)
const failed = ref(false)
async function loadList() {
  const id = ++requestId
  failed.value = false
  slide.value = 0
  loading.value = true
  try {
    let data
    if (activeSort.value === 'following') {
      // 关注动态：仅展示已关注作者的已发布文章（接口仅支持 page/size）
      data = await getFollowingFeed({ page: activePage.value, size: PAGE_SIZE })
    } else {
      data = await getArticleList({
        page: activePage.value,
        size: PAGE_SIZE,
        sort: activeSort.value,
        categoryId: activeCategoryId.value || undefined,
        tag: activeTag.value || undefined,
        keyword: activeKeyword.value || undefined
      })
    }
    if (id !== requestId) return
    articles.value = data?.list || []
    total.value = Number(data?.total) || 0
  } catch {
    if (id !== requestId) return
    failed.value = true
    articles.value = []
    total.value = 0
  } finally {
    if (id === requestId) loading.value = false
  }
}

/* ---- 右栏：热门标签 / 热门作者榜 ---- */
const hotTags = ref([])
const hotAuthors = ref([])

async function loadHotTags() {
  try {
    hotTags.value = (await getHotTags(12)) || []
  } catch {
    hotTags.value = []
  }
}

async function loadHotAuthors() {
  try {
    hotAuthors.value = (await getHotAuthors(5)) || []
  } catch {
    hotAuthors.value = []
  }
}


const hasFilters = computed(() => !!(activeCategoryId.value || activeTag.value || activeKeyword.value))
const highlights = computed(() => {
  if (activePage.value !== 1 || activeSort.value !== 'latest' || hasFilters.value || loading.value) return []
  return articles.value.filter(a => a.coverUrl && a.summary).slice(0, 5)
})
// 只从列表移除已在首屏展示的三篇，翻页仍按接口原始页码。
const featured = computed(() => {
  const items = highlights.value
  if (articles.value.length < 5 || items.length < 3) return []
  return [items[slide.value] || items[0], ...items.filter((_, i) => i !== slide.value).slice(0, 2)]
})
const feed = computed(() => articles.value.filter(item => !featured.value.includes(item)))
const popular = ref([])
async function loadPopular() {
  try {
    const data = await getArticleList({ page: 1, size: 10, sort: 'hot' })
    popular.value = (data?.list || []).filter(a => a.summary || a.tags?.length).slice(0, 5)
  } catch {
    popular.value = []
  }
}

function turn(step) {
  slide.value = (slide.value + step + highlights.value.length) % highlights.value.length
}

watch(() => route.query, () => {
  if (route.path === '/') loadList()
}, { immediate: true })
loadCategories()
loadHotTags()
loadHotAuthors()
loadPopular()
</script>

<template>
  <div class="portal-container">
    <section v-if="featured.length" class="showcase" aria-label="精选文章">
      <RouterLink v-for="(item, i) in featured" :key="item.id" :to="'/article/' + item.id"
        class="feature" :class="{ lead: i === 0 }">
        <img :src="item.coverUrl" alt="" :fetchpriority="i ? 'auto' : 'high'" />
        <span v-if="!i" class="pick"><el-icon><StarFilled /></el-icon>精选推荐</span>
        <div class="caption">
          <span v-if="i && item.categoryName" class="topic">{{ item.categoryName }}</span>
          <h2>{{ item.title }}</h2>
          <p v-if="!i">{{ item.summary }}</p>
        </div>
      </RouterLink>
      <div class="controls">
        <button v-for="(a, index) in highlights" :key="a.id" class="dot" :class="{ current: slide === index }"
          :aria-label="'第' + (index + 1) + '篇精选'" :aria-pressed="slide === index" @click="slide = index"></button>
        <button class="arrow" aria-label="上一篇精选" @click="turn(-1)"><el-icon><ArrowLeft /></el-icon></button>
        <button class="arrow" aria-label="下一篇精选" @click="turn(1)"><el-icon><ArrowRight /></el-icon></button>
      </div>
    </section>

    <div class="columns">
      <section class="stream panel" aria-label="文章列表">
        <div class="filters">
          <nav class="sort" aria-label="排序">
            <button v-for="(label, key) in SORT_LABEL" :key="key" :class="{ chosen: activeSort === key }"
              :aria-pressed="activeSort === key" @click="switchSort(key)">{{ label }}</button>
          </nav>
          <nav v-if="activeSort !== 'following'" class="categories" aria-label="分类">
            <button :class="{ selected: !activeCategoryId }" @click="selectCategory(null)">全部</button>
            <button v-for="cat in categories" :key="cat.id" :class="{ selected: activeCategoryId === Number(cat.id) }"
              @click="selectCategory(cat.id)">{{ cat.name }}</button>
          </nav>
        </div>
        <div v-if="activeSort !== 'following' && hasFilters" class="applied">
          <el-tag v-if="activeCategoryId" closable @close="selectCategory(null)">{{ activeCategoryName || activeCategoryId }}</el-tag>
          <el-tag v-if="activeTag" closable @close="selectTag('')"># {{ activeTag }}</el-tag>
          <el-tag v-if="activeKeyword" closable @close="applyFilter({ keyword: undefined, page: undefined })">{{ activeKeyword }}</el-tag>
          <span>共 {{ total }} 篇</span>
          <button @click="resetFilters">清除筛选</button>
        </div>
        <el-skeleton v-if="loading" animated :rows="5" />
        <div v-else-if="failed" class="notice">暂时无法加载文章 <button @click="loadList">重新加载</button></div>
        <div v-else-if="!articles.length" class="notice">
          {{ activeSort === 'following' ? '关注作者后，可以在这里看到他们的新文章。' : '暂时没有匹配的文章。' }}
          <RouterLink to="/">浏览全部文章</RouterLink>
        </div>
        <ArticleCard v-for="item in loading ? [] : feed" :key="item.id" :article="item" />
        <div v-if="total > PAGE_SIZE" class="pager-wrap">
          <el-pagination :current-page="activePage" :page-size="PAGE_SIZE" :total="total"
            layout="prev, pager, next" :pager-count="5" background @current-change="onPageChange" />
        </div>
      </section>

      <aside>
        <section v-if="popular.length" class="panel">
          <h3><el-icon><TrendCharts /></el-icon>热门文章<RouterLink to="/?sort=hot">查看全部 <el-icon><ArrowRight /></el-icon></RouterLink></h3>
          <RouterLink v-for="(a,i) in popular" :key="a.id" :to="'/article/' + a.id" class="rank">
            <b>{{ String(i + 1).padStart(2, '0') }}</b><span>{{ a.title }}</span>
          </RouterLink>
        </section>
        <section v-if="hotTags.length" class="panel">
          <h3><el-icon><CollectionTag /></el-icon>热门话题</h3>
          <div class="tags">
            <button v-for="tag in hotTags" :key="tag.name" :class="{ selected: activeTag === tag.name }"
              @click="applyFilter({ tag: activeTag === tag.name ? undefined : tag.name, sort: undefined, page: undefined })">
              # {{ tag.name }} <small>{{ formatCount(tag.count) }}</small>
            </button>
          </div>
        </section>
        <section v-if="hotAuthors.length" class="panel">
          <h3><el-icon><UserFilled /></el-icon>热门作者</h3>
          <div v-for="a in hotAuthors" :key="a.userId" class="author">
            <RouterLink :to="'/user/' + a.userId">
              <el-avatar :size="38" :src="a.avatarUrl || undefined">{{ (a.nickname || a.username || '云')[0] }}</el-avatar>
              <span>{{ a.nickname || a.username }}<small>{{ formatCount(a.articleCount) }} 篇文章 · {{ formatCount(a.totalViews) }} 次阅读</small></span>
            </RouterLink>
            <FollowButton v-model:followed="a.followed" :target-user-id="a.userId" size="small" />
          </div>
        </section>
      </aside>
    </div>
  </div>
</template>

<style scoped>
a { color: inherit; text-decoration: none; }
button { font-size: inherit; color: inherit; border: 0; background: none; padding: 0; cursor: pointer; }
.showcase {
  --gap: 16px;
  display: grid;
  grid-template-columns: 1.93fr 1fr;
  grid-template-rows: repeat(2, minmax(0, 1fr));
  height: clamp(330px, 29vw, 414px);
  gap: var(--gap);
  position: relative;
  margin-bottom: 22px;
}
.feature {
  min-width: 0; position: relative; overflow: hidden; isolation: isolate;
  border-radius: var(--portal-radius); background: #284240; color: white;
}
.lead { grid-area: 1 / 1 / 3 / 2; }
.feature img,.feature::after {
  position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; object-position: center; z-index: -1;
  transition: transform .45s;
}
.feature:hover img { transform: scale(1.035); }
.feature::after { content: ''; background: linear-gradient(0deg, #051716d9, transparent 84%); }
.lead::after { background: linear-gradient(0deg, #041b1be8, #081b1c76 37%, transparent 76%); }
.pick,.topic {
  display: inline-flex; align-items: center; gap: 5px; font-size: 12px; font-weight: 600;
  border-radius: 6px; padding: 4px 9px; background: #ffffff38; backdrop-filter: blur(12px);
}
.pick { position: absolute; top: 24px; left: 28px; background: #057967ec; font-size: 14px; padding: 6px 12px; }
.caption { position: absolute; inset: auto 23px 20px; }
.lead .caption { inset: auto 34px 70px; }
h2 { margin: 8px 0 0; font-size: clamp(18px,1.48vw,23px); line-height: 1.38; text-wrap: pretty; }
.lead h2 { font-size: clamp(26px,2.5vw,38px); letter-spacing: .02em; }
.caption p { font-size: 15px; margin: 10px 0 0; line-height: 1.65; color: #ffffffe6; }
.caption p,h2 { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; overflow-wrap: anywhere; }
.controls {
  grid-area: 2 / 1; z-index: 1; display: flex; align-items: center; margin: auto 30px 20px 31px;
  pointer-events: none; color: white;
}
.controls button { pointer-events: auto; }
.dot { padding: 10px 3px; }
.dot::before { content: ''; display: block; width: 7px; height: 7px; border-radius: 6px; background: #ffffff80; }
.current::before { width: 24px; background: white; }
.arrow { border-radius: 50%; border: 1px solid #ffffff80; width: 34px; height: 34px; display: grid; place-items: center; margin-left: 9px; background: #ffffff17; }
.dot + .arrow { margin-left: auto; }
.arrow:hover { background: #ffffff45; }
.columns { display: grid; grid-template-columns: minmax(0, 1fr) minmax(315px,29%); gap: 22px; align-items: start; }
.columns:not(:has(aside section)) { grid-template-columns: 1fr; }
.panel { background: white; border-radius: var(--portal-radius); border: 1px solid #e4ebe9; padding: 20px 23px; }
.stream { padding-block: 0; min-width: 0; }
.filters,nav,.applied,.tags { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.filters { justify-content: space-between; border-bottom: 1px solid #e8eeec; padding-block: 12px; }
.sort { gap: 28px; font-size: 17px; font-weight: 500; color: var(--portal-text-secondary); }
.sort button { line-height: 40px; position: relative; }
.sort .chosen { font-weight: 700; color: var(--el-color-primary); }
.chosen::after { content: ''; position: absolute; height: 3px; background: currentColor; inset: auto 0 -12px; border-radius: 3px; }
.categories,.tags,.applied { font-size: 14px; color: var(--portal-text-secondary); }
.categories button,.tags button { padding: 6px 13px; border-radius: 18px; }
.categories button:hover,.tags button:hover,.selected { background: #e4f4ef; color: var(--el-color-primary); font-weight: 600; }
.applied { padding-top: 14px; font-size: 13px; }
.applied button,.notice a,.notice button { color: var(--el-color-primary); }
.el-skeleton,.notice { padding-block: 36px; }
.notice { text-align: center; font-size: 14px; }
aside { display: grid; gap: 18px; min-width: 0; grid-template-columns: minmax(0, 1fr); }
aside .panel { min-width: 0; }
h3,h3 a,.rank,.author,.author a { display: flex; align-items: center; gap: 9px; }
h3 { font-size: 18px; margin: 0 0 14px; }
h3 > .el-icon { color: var(--el-color-primary); font-size: 22px; }
h3 a { margin-left: auto; font-size: 13px; font-weight: 400; gap: 2px; color: var(--portal-text-muted); }
aside a:hover,.sort button:hover { color: var(--el-color-primary); }
.rank { padding: 10px 0; gap: 13px; font-size: 15px; }
.rank b { font: italic 700 18px Arial; color: #92a19f; }
.rank:nth-of-type(-n+3) b { color: #e06b40; }
.rank span,.author a > span:last-child { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.tags button { background: #f3f6f5; font-size: 13px; border-radius: 7px; padding: 8px 11px; overflow-wrap: anywhere; }
small { color: var(--portal-text-muted); }
.author { padding: 8px 0; font-size: 14px; }
.author small { display: block; margin-top: 4px; }
.author a { min-width: 0; flex: 1; }
.el-avatar { flex-shrink: 0; }
@media(max-width: 980px) {
  .columns { grid-template-columns: minmax(0,1fr); gap: 16px; }
  .showcase { --gap: 12px; grid-template-columns: 1.6fr 1fr; }
  .caption { inset: auto 16px 14px; }
  .lead .caption { inset: auto 22px 64px; }
  .controls { margin: auto 20px 16px; }
}
@media(max-width: 740px) {
  .showcase { grid-template-columns: repeat(2,minmax(0,1fr)); grid-template-rows: auto 126px; height: auto; --gap: 10px; margin-bottom: 14px; }
  .lead { grid-area: 1 / 1 / 2 / 3; aspect-ratio: 2 / 1; min-height: 175px; }
  .pick { top: 12px; left: 12px; font-size: 12px; padding: 4px 10px; }
  .controls { grid-area: 1 / 1 / 2 / 3; margin: auto 12px 10px; }
  .arrow { width: 28px; height: 28px; }
  .lead .caption { inset: auto 14px 44px; }
  .lead h2 { font-size: clamp(17px,4.6vw,22px); line-height: 1.3; -webkit-line-clamp: 1; }
  .lead .caption p { font-size: 12px; margin-top: 4px; line-height: 1.4; -webkit-line-clamp: 1; }
  .caption { inset: auto 12px 12px; }
  h2 { font-size: 15px; }
  .topic { font-size: 11px; padding: 2px 6px; }
  .stream { padding-inline: 14px; }
  .filters { padding-top: 5px; }
  .categories { gap: 4px; font-size: 13px; }
  .categories button { padding: 5px 10px; }
  .chosen::after { bottom: 0; }
  .sort { font-size: 16px; width: 100%; }
}
</style>
