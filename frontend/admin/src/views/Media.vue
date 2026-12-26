<template>
  <div class="page-card">
    <!-- 上传 + 统计 -->
    <div class="toolbar">
      <el-upload
        :show-file-list="false"
        multiple
        accept="image/jpeg,image/png,image/webp,image/gif"
        :http-request="uploadOne"
        :disabled="uploading"
      >
        <el-button type="primary" :loading="uploading">
          <el-icon><UploadFilled /></el-icon>&nbsp;上传图片
        </el-button>
      </el-upload>
      <span class="upload-hint">支持 jpg / png / webp / gif，单张 ≤5MB</span>
      <div class="toolbar-spacer" />
      <el-button :icon="Refresh" circle @click="load" />
    </div>

    <!-- 卡片网格 -->
    <div v-loading="loading" class="media-grid">
      <el-empty v-if="!loading && !rows.length" description="媒体库为空，先上传几张图片吧" />
      <div v-for="m in rows" :key="m.id" class="media-card">
        <div class="media-thumb" @click="preview(m)">
          <img :src="m.url" :alt="m.originalName" loading="lazy" />
        </div>
        <div class="media-meta">
          <span class="media-name ellipsis-1" :title="m.originalName">{{ m.originalName }}</span>
          <span class="media-sub">{{ formatSize(m.size) }} · {{ formatDateTime(m.createdAt) }}</span>
        </div>
        <div class="media-actions">
          <el-button size="small" text type="primary" @click="copyUrl(m)">复制 URL</el-button>
          <el-button size="small" text type="danger" @click="doDelete(m)">删除</el-button>
        </div>
      </div>
    </div>

    <!-- 分页 -->
    <div class="pager" v-if="total > 0">
      <el-pagination
        v-model:current-page="query.page"
        v-model:page-size="query.size"
        :total="total"
        :page-sizes="[12, 24, 48]"
        layout="total, sizes, prev, pager, next"
        @size-change="load"
        @current-change="load"
      />
    </div>

    <!-- 大图预览 -->
    <el-image-viewer
      v-if="viewer.visible"
      :url-list="[viewer.url]"
      teleported
      @close="viewer.visible = false"
    />
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { Refresh } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listMedia } from '@/api/admin'
import { uploadMedia, deleteMedia } from '@/api/media'
import { formatDateTime, formatSize } from '@/utils/format'

const query = reactive({ page: 1, size: 24 })
const rows = ref([])
const total = ref(0)
const loading = ref(false)
const uploading = ref(false)

const viewer = reactive({ visible: false, url: '' })

async function load() {
  loading.value = true
  try {
    const page = await listMedia({ page: query.page, size: query.size })
    rows.value = page?.list || []
    total.value = Number(page?.total || 0)
  } catch {
    // 错误已由拦截器提示
  } finally {
    loading.value = false
  }
}

async function uploadOne({ file }) {
  uploading.value = true
  try {
    await uploadMedia(file)
    ElMessage.success(`${file.name || '图片'} 上传成功`)
    query.page = 1
    load()
  } catch {
    // 错误已由拦截器提示
  } finally {
    uploading.value = false
  }
}

function preview(m) {
  viewer.url = m.url
  viewer.visible = true
}

async function copyUrl(m) {
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(m.url)
    } else {
      // 兼容非 https / 旧浏览器
      const input = document.createElement('textarea')
      input.value = m.url
      input.style.position = 'fixed'
      input.style.opacity = '0'
      document.body.appendChild(input)
      input.select()
      document.execCommand('copy')
      document.body.removeChild(input)
    }
    ElMessage.success('URL 已复制')
  } catch {
    ElMessage.error('复制失败，请手动复制：' + m.url)
  }
}

async function doDelete(m) {
  try {
    await ElMessageBox.confirm(
      `确定删除「${m.originalName}」吗？正在引用该图片的文章将失效。`,
      '删除确认',
      { type: 'error', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  try {
    await deleteMedia(m.id)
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
.upload-hint {
  font-size: 12px;
  color: #8c8c8c;
}

.toolbar-spacer {
  flex: 1;
}

.media-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 14px;
  min-height: 200px;
}

.media-card {
  border: 1px solid #f0f0f0;
  border-radius: 8px;
  overflow: hidden;
  background: #fff;
  transition: box-shadow 0.2s;
  display: flex;
  flex-direction: column;
}

.media-card:hover {
  box-shadow: 0 4px 14px rgba(0, 0, 0, 0.08);
}

.media-thumb {
  height: 140px;
  cursor: zoom-in;
  background: #fafafa center / contain no-repeat;
  overflow: hidden;
}

.media-thumb img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.media-meta {
  padding: 8px 10px 0;
}

.media-name {
  display: block;
  font-size: 13px;
  color: #262626;
}

.media-sub {
  display: block;
  font-size: 12px;
  color: #8c8c8c;
  margin-top: 2px;
}

.media-actions {
  display: flex;
  justify-content: space-between;
  padding: 4px 6px;
}
</style>
