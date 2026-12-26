<script setup>
import { ref, computed, onMounted } from 'vue'
import { getArchives } from '@/api/article'
import { formatDate } from '@/utils/format'

const loading = ref(false)
const groups = ref([])

const total = computed(() =>
  groups.value.reduce(
    (sum, g) => sum + (g.months || []).reduce((s, m) => s + (m.items || []).length, 0),
    0
  )
)

async function load() {
  loading.value = true
  try {
    const data = await getArchives()
    groups.value = Array.isArray(data) ? data : []
  } catch {
    groups.value = []
  } finally {
    loading.value = false
  }
}

function scrollToYear(year) {
  document
    .getElementById(`archive-year-${year}`)
    ?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

onMounted(load)
</script>

<template>
  <div class="portal-container">
    <div class="archive-page">
      <!-- 杂志卷首：刊名 + 总量 + 年份导航 -->
      <header class="archive-hero">
        <div class="archive-hero__text">
          <h1 class="archive-hero__title">归档</h1>
          <p class="archive-hero__sub">
            按发布时间浏览，共收录 <strong>{{ total }}</strong> 篇文章
          </p>
        </div>
        <nav v-if="groups.length" class="archive-hero__nav">
          <button
            v-for="group in groups"
            :key="group.year"
            class="archive-hero__year-chip"
            type="button"
            @click="scrollToYear(group.year)"
          >
            {{ group.year }}
            <span class="archive-hero__year-count">
              {{ (group.months || []).reduce((s, m) => s + (m.items || []).length, 0) }}
            </span>
          </button>
        </nav>
      </header>

      <!-- 年卷时间轴：宽屏双栏，窄屏单栏 -->
      <div v-loading="loading" class="archive-body">
        <template v-if="groups.length">
          <div class="archive-grid">
            <section
              v-for="group in groups"
              :id="`archive-year-${group.year}`"
              :key="group.year"
              class="archive-year-card"
            >
              <h2 class="archive-year">
                <span class="archive-year__num">{{ group.year }}</span>
                <span class="archive-year__suffix">年</span>
                <span class="archive-year__line"></span>
                <span class="archive-year__count">
                  {{ (group.months || []).reduce((s, m) => s + (m.items || []).length, 0) }} 篇
                </span>
              </h2>

              <div class="archive-timeline">
                <div v-for="month in group.months || []" :key="month.month" class="archive-month-group">
                  <h3 class="archive-month">{{ month.month }} 月</h3>

                  <RouterLink
                    v-for="item in month.items || []"
                    :key="item.id"
                    class="archive-item"
                    :to="`/article/${item.id}`"
                  >
                    <span class="archive-date">{{ formatDate(item.date) }}</span>
                    <span class="archive-title">{{ item.title }}</span>
                    <span class="archive-arrow">→</span>
                  </RouterLink>
                </div>
              </div>
            </section>
          </div>
        </template>

        <el-empty v-else-if="!loading" description="暂无归档" />
      </div>
    </div>
  </div>
</template>

<style scoped>
.archive-page {
  max-width: 1160px;
  margin: auto;
  --yx-serif: 'Noto Serif SC', 'Source Han Serif SC', 'Songti SC', 'STSong', 'SimSun', Georgia, serif;
  --yx-line: #e8eeec;
  --yx-tint: rgba(8, 126, 112, 0.06);
}

/* ---- 卷首横幅 ---- */
.archive-hero {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  background: linear-gradient(135deg, rgba(8, 126, 112, 0.1), rgba(8, 126, 112, 0.03) 60%, transparent),
    var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 26px 30px 22px;
  margin-bottom: 18px;
}

.archive-hero__title {
  font-family: var(--yx-serif);
  font-size: 30px;
  font-weight: 700;
  margin: 0 0 6px;
  letter-spacing: 6px;
  color: var(--portal-text-primary, #2e3135);
}

.archive-hero__title::after {
  content: '';
  display: block;
  width: 42px;
  height: 3px;
  margin-top: 8px;
  border-radius: 2px;
  background: var(--el-color-primary);
}

.archive-hero__sub {
  margin: 0;
  font-size: 13px;
  color: var(--portal-text-secondary, #5b5c60);
}

.archive-hero__sub strong {
  color: var(--el-color-primary);
  font-weight: 700;
}

.archive-hero__nav {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.archive-hero__year-chip {
  border: 1px solid var(--yx-line);
  background: #fff;
  border-radius: 999px;
  padding: 6px 14px;
  font-size: 13px;
  font-weight: 600;
  color: var(--portal-text-secondary, #5b5c60);
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  transition: all 0.18s ease;
  font-family: inherit;
}

.archive-hero__year-chip:hover {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary-light-7);
  background: var(--yx-tint);
}

.archive-hero__year-count {
  font-size: 11px;
  font-weight: 500;
  color: var(--el-color-primary);
  background: var(--yx-tint);
  border-radius: 999px;
  padding: 1px 7px;
}

/* ---- 年卷网格：宽屏双栏 ---- */
.archive-body {
  min-height: 200px;
}

@media (min-width: 980px) {
  .archive-year-card:only-child .archive-month-group {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    column-gap: 30px;
  }
  .archive-month { grid-column: 1 / -1; }
  .archive-item { min-width: 0; }
}
.archive-grid > :only-child { grid-column: 1 / -1; }
.archive-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px;
  align-items: start;
}

.archive-year-card {
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  padding: 22px 24px 16px;
  scroll-margin-top: 112px;
}

.archive-year {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin: 0 0 16px;
  color: var(--portal-text-primary, #2e3135);
}

.archive-year__num {
  font-family: var(--yx-serif);
  font-size: 26px;
  font-weight: 700;
  line-height: 1;
  color: var(--el-color-primary);
}

.archive-year__suffix {
  font-size: 14px;
  font-weight: 600;
}

.archive-year__line {
  flex: 1;
  height: 1px;
  background: var(--yx-line);
  align-self: center;
  margin: 0 10px;
}

.archive-year__count {
  font-size: 12px;
  font-weight: 500;
  color: var(--portal-text-muted, #8a8f99);
}

/* ---- 时间轴：月份节点 + 条目 ---- */
.archive-timeline {
  margin-left: 5px;
  padding-left: 16px;
  border-left: 2px solid var(--el-color-primary-light-7);
}

.archive-month-group + .archive-month-group {
  margin-top: 6px;
}

.archive-month {
  position: relative;
  font-size: 14px;
  font-weight: 600;
  color: var(--portal-text-secondary, #5b5c60);
  margin: 10px 0 6px;
}

.archive-month::before {
  content: '';
  position: absolute;
  left: -21px;
  top: 50%;
  transform: translateY(-50%);
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--el-color-primary);
  box-shadow: 0 0 0 3px var(--yx-tint);
}

.archive-item {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 8px 10px;
  border-radius: 10px;
  text-decoration: none;
  transition: background 0.15s ease;
}

.archive-item:hover {
  background: var(--yx-tint);
}

.archive-item .archive-date {
  color: var(--portal-text-muted, #8a8f99);
  font-size: 12px;
  flex-shrink: 0;
  width: 76px;
  font-variant-numeric: tabular-nums;
}

.archive-item .archive-title {
  color: var(--portal-text-primary, #2e3135);
  font-size: 14.5px;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  transition: color 0.15s ease;
}

.archive-item:hover .archive-title {
  color: var(--el-color-primary);
}

.archive-arrow {
  margin-left: auto;
  font-size: 12px;
  color: transparent;
  transition: color 0.15s ease;
  flex-shrink: 0;
}

.archive-item:hover .archive-arrow {
  color: var(--el-color-primary);
}

/* ---- 响应式 ---- */
@media (max-width: 1100px) {
  .archive-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 640px) {
  .archive-hero {
    padding: 20px 18px 18px;
    border-radius: 12px;
  }

  .archive-hero__title {
    font-size: 24px;
    letter-spacing: 4px;
  }

  .archive-year-card {
    padding: 18px 14px 12px;
  }

  .archive-item {
    flex-wrap: wrap;
    gap: 4px 10px;
    padding: 8px 6px;
  }

  .archive-item .archive-title {
    white-space: normal;
    flex: 1 1 100%;
    order: 3;
  }

  .archive-item .archive-date {
    width: auto;
  }

  .archive-arrow {
    display: none;
  }
}
</style>
