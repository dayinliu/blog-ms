<script setup>
import { ref, computed, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Search } from '@element-plus/icons-vue'
import { search, suggest } from '@/api/search'
import { getCategoryList } from '@/api/article'
import { formatDateTime, formatCount } from '@/utils/format'

const route = useRoute()
const router = useRouter()

const PAGE_SIZE = 10

/* ---- 搜索词：唯一事实来源是 URL ?q= ---- */
const q = computed(() => {
  const raw = route.query.q
  return typeof raw === 'string' ? raw.trim() : ''
})

const keyword = ref(q.value)
watch(q, (v) => {
  keyword.value = v
})

const categoryId = computed(() => {
  const n = Number(route.query.categoryId)
  return Number.isInteger(n) && n > 0 ? n : null
})

const page = computed(() => {
  const n = Number(route.query.page)
  return Number.isInteger(n) && n > 0 ? n : 1
})

/* ---- 搜索建议 ---- */
const suggestions = ref([])
let suggestTimer = null

function onSuggestInput(value) {
  clearTimeout(suggestTimer)
  const text = (value || '').trim()
  if (!text) {
    suggestions.value = []
    return
  }
  suggestTimer = setTimeout(async () => {
    try {
      suggestions.value = (await suggest(text)) || []
    } catch {
      suggestions.value = []
    }
  }, 300)
}

function gotoSearch(patch = {}) {
  const next = { ...buildQuery(), ...patch }
  router.push({ query: next }).catch(() => {
    /* 重复导航静默忽略 */
  })
}

function buildQuery(overrides = {}) {
  const query = {}
  const kw = overrides.q ?? q.value
  const cat = overrides.categoryId ?? categoryId.value
  const p = overrides.page ?? page.value
  if (kw) query.q = kw
  if (cat) query.categoryId = cat
  if (p > 1) query.page = p
  return query
}

function onSearch() {
  gotoSearch({ q: keyword.value.trim() || undefined, page: undefined })
}

function onCategoryChange(id) {
  gotoSearch({ categoryId: id || undefined, page: undefined })
}

function onPageChange(p) {
  gotoSearch({ page: p > 1 ? p : undefined })
  window.scrollTo({ top: 0, behavior: 'smooth' })
}

/* ---- 结果加载 ---- */
const loading = ref(false)
const hits = ref([])
const total = ref(0)
const categories = ref([])

async function load() {
  if (!q.value) {
    hits.value = []
    total.value = 0
    return
  }
  loading.value = true
  try {
    const data = await search({
      q: q.value,
      page: page.value,
      size: PAGE_SIZE,
      categoryId: categoryId.value || undefined
    })
    hits.value = data?.list || []
    total.value = Number(data?.total) || 0
  } catch {
    hits.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

watch(
  () => [q.value, categoryId.value, page.value],
  () => load(),
  { immediate: true }
)

getCategoryList()
  .then((list) => (categories.value = list || []))
  .catch(() => {})

/* ---- 高亮白名单清洗：先全量转义，再仅放行 <em>/</em> 标签 ---- */

function escapeHtml(s) {
  return String(s ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
}

/**
 * 安全清洗 ES 高亮片段：所有 HTML 转义后，只恢复 &lt;em&gt; 与 &lt;/em&gt;
 * （带属性注入的形如 &lt;em onclick=...&gt; 不会被恢复，保持转义文本）
 */
function sanitizeHighlight(fragment) {
  return escapeHtml(fragment).replace(/&lt;(\/?)em&gt;/gi, '<$1em>')
}

/** highlight 为 Map<字段, string[]>（title/summary 片段数组，含 <em>） */
function titleHtml(hit) {
  const frags = hit?.highlight?.title
  if (frags && frags.length) return frags.map(sanitizeHighlight).join(' ... ')
  return escapeHtml(hit?.title)
}

function summaryHtml(hit) {
  const frags = hit?.highlight?.summary
  if (frags && frags.length) return frags.map(sanitizeHighlight).join(' ... ')
  return escapeHtml((hit?.summary || '').slice(0, 180))
}

function goDetail(hit) {
  router.push(`/article/${hit.id}`)
}

function goAuthor(authorId) {
  if (authorId) router.push(`/user/${authorId}`)
}
</script>

<template>
  <div class="portal-container">
    <div class="search-page">
      <!-- 检索横幅 -->
      <header class="search-hero">
        <h1 class="search-hero__title">搜索</h1>
        <div class="search-bar">
          <el-autocomplete
            v-model="keyword"
            class="search-bar__input"
            placeholder="搜索文章标题 / 摘要 / 正文..."
            :trigger-on-focus="false"
            :fetch-suggestions="(_q, cb) => cb(suggestions.map((s) => ({ value: s })))"
            value-key="value"
            clearable
            @input="onSuggestInput"
            @select="(item) => gotoSearch({ q: item.value, page: undefined })"
            @keyup.enter="onSearch"
          >
            <template #prefix>
              <el-icon><Search /></el-icon>
            </template>
          </el-autocomplete>

          <el-select
            :model-value="categoryId"
            class="search-bar__category"
            placeholder="全部分类"
            clearable
            @change="onCategoryChange"
          >
            <el-option
              v-for="cat in categories"
              :key="cat.id"
              :label="cat.name"
              :value="cat.id"
            />
          </el-select>
        </div>
        <div v-if="q" class="search-meta">
          共找到 <strong>{{ total }}</strong> 条与「{{ q }}」相关的结果
        </div>
      </header>

      <!-- 结果列表 -->
      <div class="search-card">
        <div v-loading="loading" class="search-results">
          <template v-if="hits.length">
            <div v-for="hit in hits" :key="hit.id" class="search-hit" @click="goDetail(hit)">
              <div class="search-hit__cover" :class="{ 'search-hit__cover--empty': !hit.coverUrl }">
                <img v-if="hit.coverUrl" :src="hit.coverUrl" :alt="hit.title" loading="lazy" />
                <span v-else class="search-hit__cover-mark">云</span>
              </div>
              <div class="search-hit__body">
                <!-- eslint-disable-next-line vue/no-v-html —— 已做 <em> 白名单清洗 -->
                <h3 class="search-hit__title" v-html="titleHtml(hit)"></h3>
                <!-- eslint-disable-next-line vue/no-v-html —— 已做 <em> 白名单清洗 -->
                <p class="search-hit__summary" v-html="summaryHtml(hit)"></p>
                <div class="search-hit__meta">
                  <span
                    v-if="hit.authorId"
                    class="search-hit__author"
                    @click.stop="goAuthor(hit.authorId)"
                  >{{ hit.authorNickname || hit.authorName || '佚名' }}</span>
                  <span class="meta-divider"></span>
                  <el-tag v-if="hit.categoryName" size="small" effect="plain" round>
                    {{ hit.categoryName }}
                  </el-tag>
                  <span>{{ formatDateTime(hit.publishedAt || hit.createdAt) }}</span>
                  <span v-if="hit.likeCount != null" class="search-hit__like">
                    {{ formatCount(hit.likeCount) }} 赞
                  </span>
                </div>
                <div v-if="(hit.tags || []).length" class="search-hit__tags">
                  <span v-for="tag in hit.tags" :key="tag" class="search-hit__tag"># {{ tag }}</span>
                </div>
              </div>
            </div>
          </template>

          <el-empty
            v-else-if="!loading && q"
            :description="`没有找到与「${q}」相关的文章，换个关键词试试`"
          />
          <el-empty v-else-if="!loading" description="输入关键词开始搜索" />
        </div>

        <div class="pager-wrap">
          <el-pagination
            :current-page="page"
            :page-size="PAGE_SIZE"
            :total="total"
            layout="prev, pager, next, total"
            background
            hide-on-single-page
            @current-change="onPageChange"
          />
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.search-page {
  max-width: 1160px;
  margin: auto;
  --yx-line: #e8eeec;
  --yx-tint: rgba(8, 126, 112, 0.06);
}

/* ---- 检索横幅 ---- */
.search-hero {
  background:
    radial-gradient(circle at 94% 0%, rgba(8, 126, 112, 0.14), transparent 42%),
    linear-gradient(120deg, rgba(8, 126, 112, 0.08), rgba(8, 126, 112, 0.02)),
    var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 22px 28px 20px;
  margin-bottom: 16px;
}

.search-hero__title {
  font-family: 'Noto Serif SC', 'Source Han Serif SC', 'Songti SC', 'STSong', 'SimSun', Georgia, serif;
  font-size: 24px;
  font-weight: 700;
  letter-spacing: 6px;
  margin: 0 0 14px;
  color: var(--portal-text-primary, #2e3135);
}

.search-bar {
  display: flex;
  gap: 12px;
  align-items: center;
}

.search-bar__input {
  flex: 1;
  min-width: 0;
}

.search-bar__input :deep(.el-input__wrapper),
.search-bar__category :deep(.el-input__wrapper) {
  border-radius: 999px;
  padding-left: 16px;
}

.search-bar__input :deep(.el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 1px var(--el-color-primary) inset;
}

.search-bar__category {
  width: 160px;
  flex-shrink: 0;
}

.search-meta {
  margin: 14px 0 0;
  font-size: 14px;
  color: var(--portal-text-secondary, #5b5c60);
}

.search-meta strong {
  color: var(--el-color-primary);
  font-weight: 700;
}

/* ---- 结果卡 ---- */
.search-card {
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 8px 22px 12px;
}

.search-results {
  min-height: 200px;
}

.search-hit {
  display: flex;
  gap: 18px;
  padding: 18px 10px;
  cursor: pointer;
  border-radius: 12px;
  transition: background 0.15s ease;
}

.search-hit + .search-hit {
  border-top: 1px solid #f0f4f3;
}

.search-hit:hover {
  background: var(--yx-tint);
}

.search-hit__cover {
  width: 148px;
  height: 94px;
  flex-shrink: 0;
  border-radius: 10px;
  overflow: hidden;
  background: var(--yx-tint);
}

.search-hit__cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.search-hit__cover--empty {
  display: flex;
  align-items: center;
  justify-content: center;
}

.search-hit__cover-mark {
  font-family: 'Noto Serif SC', 'Source Han Serif SC', 'Songti SC', 'STSong', 'SimSun', Georgia, serif;
  font-size: 30px;
  color: rgba(8, 126, 112, 0.3);
}

.search-hit__body {
  flex: 1;
  min-width: 0;
}

.search-hit__title {
  margin: 2px 0 8px;
  font-size: 17px;
  font-weight: 600;
  color: var(--portal-text-primary, #2e3135);
  line-height: 1.4;
  overflow-wrap: anywhere;
}

.search-hit:hover .search-hit__title {
  color: var(--el-color-primary);
}

.search-hit__summary {
  margin: 0 0 10px;
  font-size: 13.5px;
  color: var(--portal-text-secondary, #5b5c60);
  line-height: 1.7;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.search-hit__meta {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 12.5px;
  color: var(--portal-text-muted, #8a8f99);
}

.meta-divider {
  width: 1px;
  height: 11px;
  background: var(--yx-line);
}

.search-hit__author {
  color: var(--portal-text-secondary, #5b5c60);
  font-weight: 500;
}

.search-hit__author:hover {
  color: var(--el-color-primary);
}

.search-hit__like {
  color: var(--portal-text-muted, #8a8f99);
}

.search-hit__tags {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 8px;
}

.search-hit__tag {
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
  background: var(--el-fill-color-light, #f5f7fa);
  border-radius: 999px;
  padding: 2px 9px;
}

/* ES 高亮 <em> 样式：品牌绿强调 */
.search-hit__title :deep(em),
.search-hit__summary :deep(em) {
  font-style: normal;
  font-weight: 700;
  color: var(--el-color-primary);
  background: var(--yx-tint);
  border-radius: 3px;
  padding: 0 1px;
}

/* ---- 响应式 ---- */
@media (max-width: 640px) {
  .search-hero {
    padding: 18px 16px;
    border-radius: 12px;
  }

  .search-hero__title {
    font-size: 20px;
    letter-spacing: 4px;
  }

  .search-bar {
    flex-direction: column;
    align-items: stretch;
  }

  .search-bar__category {
    width: 100%;
  }

  .search-card {
    padding: 4px 10px 10px;
  }

  .search-hit {
    gap: 12px;
    padding: 14px 6px;
  }

  .search-hit__cover {
    width: 96px;
    height: 68px;
  }

  .search-hit__cover-mark {
    font-size: 20px;
  }
}
</style>
