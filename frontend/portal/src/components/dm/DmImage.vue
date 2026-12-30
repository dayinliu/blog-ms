<script setup>
import { ref, watch, nextTick, onBeforeUnmount } from 'vue'
import { Picture, Close, RefreshRight } from '@element-plus/icons-vue'
import { loadDmImage, revokeDmImageUrl } from '@/api/dm'
import { useAuthStore } from '@/stores/auth'

const props = defineProps({
  messageId: { type: String, required: true },
  recalled: { type: Boolean, default: false },
  alt: { type: String, default: '私信图片' }
})

const auth = useAuthStore()

const loading = ref(false)
const objectUrl = ref('')
const errorMsg = ref('')
const errorStatus = ref(null)
const previewOpen = ref(false)
const triggerRef = ref(null)
const closeBtnRef = ref(null)

let loadSeq = 0
let activeController = null

function abortInFlight() {
  if (activeController) {
    try {
      activeController.abort()
    } catch {
      /* ignore */
    }
    activeController = null
  }
}

function isAbortError(err) {
  return err?.code === 'ERR_CANCELED' || err?.name === 'AbortError' || err?.name === 'CanceledError'
}

function releaseUrl() {
  if (objectUrl.value) {
    revokeDmImageUrl(objectUrl.value)
    objectUrl.value = ''
  }
}

async function fetchImage() {
  const seq = ++loadSeq
  abortInFlight()
  releaseUrl()
  errorMsg.value = ''
  errorStatus.value = null
  previewOpen.value = false

  if (props.recalled || !props.messageId) {
    loading.value = false
    return
  }

  const controller = typeof AbortController === 'function' ? new AbortController() : null
  activeController = controller
  loading.value = true
  try {
    const result = await loadDmImage(props.messageId, { signal: controller?.signal })
    if (seq !== loadSeq || props.recalled) {
      revokeDmImageUrl(result?.url)
      return
    }
    objectUrl.value = result.url
  } catch (err) {
    if (seq !== loadSeq || isAbortError(err)) return
    errorStatus.value = err?.status ?? null
    errorMsg.value = err?.message || '图片暂不可用'
  } finally {
    if (activeController === controller) {
      activeController = null
    }
    if (seq === loadSeq) {
      loading.value = false
    }
  }
}

function openPreview() {
  if (!objectUrl.value || props.recalled) return
  previewOpen.value = true
  nextTick(() => {
    closeBtnRef.value?.focus?.()
  })
}

function closePreview() {
  if (!previewOpen.value) return
  previewOpen.value = false
  nextTick(() => {
    triggerRef.value?.focus?.()
  })
}

function onKeydown(e) {
  if (e.key === 'Escape' && previewOpen.value) {
    e.preventDefault()
    closePreview()
  }
}

watch(previewOpen, (open) => {
  if (typeof window === 'undefined') return
  if (open) {
    window.addEventListener('keydown', onKeydown)
  } else {
    window.removeEventListener('keydown', onKeydown)
  }
})

watch(
  () => [props.messageId, props.recalled, auth.token, auth.user?.id],
  ([id, recalled, token]) => {
    if (recalled || !id || !token) {
      loadSeq += 1
      abortInFlight()
      previewOpen.value = false
      releaseUrl()
      loading.value = false
      errorMsg.value = recalled ? '图片已撤回' : ''
      return
    }
    fetchImage()
  },
  { immediate: true }
)

onBeforeUnmount(() => {
  loadSeq += 1
  abortInFlight()
  if (typeof window !== 'undefined') {
    window.removeEventListener('keydown', onKeydown)
  }
  previewOpen.value = false
  releaseUrl()
})
</script>

<template>
  <div class="dm-image">
    <div v-if="loading" class="dm-image__placeholder" aria-busy="true" aria-label="图片加载中">
      <el-icon class="dm-image__icon is-loading"><Picture /></el-icon>
      <span>加载中…</span>
    </div>

    <button
      v-else-if="objectUrl"
      ref="triggerRef"
      type="button"
      class="dm-image__btn"
      :aria-label="`${alt}，点击查看大图`"
      @click="openPreview"
    >
      <img :src="objectUrl" :alt="alt" class="dm-image__img" />
    </button>

    <div v-else class="dm-image__error" role="status">
      <el-icon class="dm-image__icon"><Picture /></el-icon>
      <span>{{ errorMsg || '图片不可用' }}</span>
      <button
        v-if="!recalled && errorStatus !== 403 && errorStatus !== 404"
        type="button"
        class="dm-image__retry"
        @click="fetchImage"
      >
        <el-icon><RefreshRight /></el-icon>
        重试
      </button>
    </div>

    <Teleport to="body">
      <div
        v-if="previewOpen && objectUrl"
        class="dm-lightbox"
        role="dialog"
        aria-modal="true"
        aria-label="图片预览"
        @click.self="closePreview"
      >
        <button
          ref="closeBtnRef"
          type="button"
          class="dm-lightbox__close"
          aria-label="关闭预览"
          @click="closePreview"
        >
          <el-icon><Close /></el-icon>
        </button>
        <img :src="objectUrl" :alt="alt" class="dm-lightbox__img" />
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.dm-image {
  display: inline-block;
  max-width: 100%;
}

.dm-image__btn {
  display: block;
  padding: 0;
  border: none;
  background: transparent;
  cursor: zoom-in;
  border-radius: 10px;
  overflow: hidden;
  max-width: 100%;
}

.dm-image__img {
  display: block;
  max-width: min(260px, 60vw);
  max-height: 260px;
  width: auto;
  height: auto;
  object-fit: contain;
  border-radius: 10px;
  background: #f0f4f3;
}

.dm-image__placeholder,
.dm-image__error {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  width: 160px;
  min-height: 110px;
  padding: 12px;
  border-radius: 10px;
  background: #f2f6f5;
  color: var(--portal-text-muted, #6a7c79);
  font-size: 12px;
  text-align: center;
}

.dm-image__icon {
  font-size: 20px;
}

.dm-image__retry {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 10px;
  min-height: 28px;
  border: 1px solid #d5e0dd;
  border-radius: 999px;
  background: #fff;
  color: var(--el-color-primary);
  font-size: 12px;
  cursor: pointer;
}

.dm-lightbox {
  position: fixed;
  inset: 0;
  z-index: 3000;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: rgba(15, 23, 22, 0.86);
}

.dm-lightbox__close {
  position: fixed;
  top: max(16px, env(safe-area-inset-top));
  right: max(16px, env(safe-area-inset-right));
  width: 44px;
  height: 44px;
  border: none;
  border-radius: 50%;
  background: rgba(255, 255, 255, 0.16);
  color: #fff;
  font-size: 22px;
  display: flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.dm-lightbox__close:hover {
  background: rgba(255, 255, 255, 0.28);
}

.dm-lightbox__img {
  max-width: min(92vw, 1200px);
  max-height: 88vh;
  object-fit: contain;
  border-radius: 8px;
  box-shadow: 0 12px 36px rgba(0, 0, 0, 0.45);
}
</style>
