<script setup>
import { ref, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { Plus, Delete } from '@element-plus/icons-vue'
import { uploadImage, deleteMedia } from '@/api/media'

/**
 * 通用图片上传器（走 /api/v1/media/upload，真实 MinIO 存储）。
 * 支持单图预览 / 移除；移除时可选同步删除后端素材（removeRemote）。
 */
const props = defineProps({
  modelValue: { type: String, default: '' },
  /** 上传后是否同步登记删除后端素材（头像等替换场景建议 false，素材库场景 true） */
  removeRemote: { type: Boolean, default: false },
  /** 展示形状 square=封面类 / circle=头像 */
  shape: { type: String, default: 'square' },
  width: { type: Number, default: 160 },
  height: { type: Number, default: 90 },
  tip: { type: String, default: '支持 jpg/png/webp/gif，≤ 5MB' }
})

const emit = defineEmits(['update:modelValue', 'uploaded'])

const uploading = ref(false)
const lastMediaId = ref(null)

const hasImage = computed(() => Boolean(props.modelValue))

function pickFile() {
  const input = document.createElement('input')
  input.type = 'file'
  input.accept = 'image/jpeg,image/png,image/webp,image/gif'
  input.onchange = () => {
    const file = input.files && input.files[0]
    if (file) doUpload(file)
  }
  input.click()
}

async function doUpload(file) {
  if (file.size > 5 * 1024 * 1024) {
    ElMessage.warning('图片不能超过 5MB')
    return
  }
  uploading.value = true
  try {
    const media = await uploadImage(file)
    lastMediaId.value = media?.id ?? null
    emit('update:modelValue', media?.url || '')
    emit('uploaded', media)
    ElMessage.success('上传成功')
  } catch {
    /* 拦截器已提示 */
  } finally {
    uploading.value = false
  }
}

async function onRemove() {
  const url = props.modelValue
  const mediaId = lastMediaId.value
  emit('update:modelValue', '')
  lastMediaId.value = null
  if (props.removeRemote && mediaId) {
    try {
      await deleteMedia(mediaId)
    } catch {
      /* 删除失败不阻塞前端移除 */
    }
  }
  return url
}
</script>

<template>
  <div class="img-uploader">
    <div
      class="img-uploader__box"
      :class="[`img-uploader__box--${shape}`, { 'is-uploading': uploading }]"
      :style="{
        width: `${width}px`,
        height: `${height}px`
      }"
      @click="!hasImage && pickFile()"
    >
      <img v-if="hasImage" :src="modelValue" alt="预览" />
      <div v-else class="img-uploader__placeholder">
        <el-icon v-if="!uploading" :size="22"><Plus /></el-icon>
        <span v-else class="img-uploader__loading">上传中…</span>
      </div>
      <div v-if="hasImage" class="img-uploader__mask">
        <el-icon title="重新上传" @click.stop="pickFile"><Plus /></el-icon>
        <el-icon title="移除" @click.stop="onRemove"><Delete /></el-icon>
      </div>
    </div>
    <div v-if="tip && !hasImage" class="img-uploader__tip">{{ tip }}</div>
  </div>
</template>

<style scoped>
.img-uploader__box {
  position: relative;
  border: 1px dashed var(--el-border-color);
  border-radius: 8px;
  overflow: hidden;
  background: var(--el-fill-color-lighter);
  cursor: pointer;
  transition: border-color 0.2s;
}

.img-uploader__box:hover {
  border-color: var(--el-color-primary);
}

.img-uploader__box--circle {
  border-radius: 50%;
}

.img-uploader__box img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}

.img-uploader__placeholder {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--el-text-color-placeholder);
}

.img-uploader__loading {
  font-size: 12px;
  color: var(--el-text-color-placeholder);
}

.img-uploader__mask {
  position: absolute;
  inset: 0;
  background: rgba(0, 0, 0, 0.45);
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 16px;
  color: #fff;
  font-size: 18px;
  opacity: 0;
  transition: opacity 0.2s;
}

.img-uploader__box:hover .img-uploader__mask {
  opacity: 1;
}

.img-uploader__tip {
  margin-top: 6px;
  font-size: 12px;
  color: var(--portal-text-muted);
}
</style>
