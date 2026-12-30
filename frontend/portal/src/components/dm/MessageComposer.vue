<script setup>
import { ref, computed, watch, nextTick } from 'vue'
import { ElMessage } from 'element-plus'
import { Picture, Promotion, RefreshRight, Close } from '@element-plus/icons-vue'
import { countCodePoints, DM_MAX_TEXT_LENGTH, validateDmImageFile } from '@/utils/dm'

const props = defineProps({
  peerId: { type: String, default: '' },
  draft: { type: String, default: '' },
  permission: {
    type: Object,
    default: () => ({ canText: false, canImage: false, reason: null, unlocked: false })
  },
  sending: { type: Boolean, default: false },
  uploading: { type: Boolean, default: false },
  pendingRetry: { type: Object, default: null },
  isMobile: { type: Boolean, default: false }
})

const emit = defineEmits(['update:draft', 'send-text', 'send-image-file', 'retry', 'discard-retry'])

const fileInputRef = ref(null)
const textareaRef = ref(null)

const charCount = computed(() => countCodePoints(props.draft))
const isOverLimit = computed(() => charCount.value > DM_MAX_TEXT_LENGTH)
const canText = computed(() => Boolean(props.permission?.canText))
const canImage = computed(() => Boolean(props.permission?.canImage))

const sendDisabled = computed(
  () =>
    !props.peerId ||
    !canText.value ||
    props.sending ||
    props.uploading ||
    Boolean(props.pendingRetry) ||
    !props.draft.trim() ||
    isOverLimit.value
)

const imageDisabled = computed(
  () =>
    !props.peerId ||
    !canImage.value ||
    props.sending ||
    props.uploading ||
    Boolean(props.pendingRetry)
)

const restrictionBanner = computed(() => {
  if (!props.peerId) return ''
  if (props.permission?.reason) return props.permission.reason
  if (!canText.value && !canImage.value) return '当前无法向对方发送消息'
  if (canText.value && !canImage.value) {
    return '陌生人首发阶段仅允许发送一条纯文本消息，对方回复或关注你后可解锁图片'
  }
  return ''
})

const placeholderText = computed(() => {
  if (!canText.value) return '当前不可发送消息'
  return props.isMobile
    ? '输入私信内容…'
    : '输入私信内容（Enter 发送，Shift+Enter 换行）'
})

function autoResize() {
  const el = textareaRef.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = `${Math.min(el.scrollHeight, 132)}px`
}

watch(
  () => props.draft,
  () => nextTick(autoResize)
)

function onInput(e) {
  emit('update:draft', e.target.value)
}

function onSubmit() {
  if (sendDisabled.value) return
  emit('send-text', props.draft)
}

function onKeydown(e) {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    onSubmit()
  }
}

function triggerPickImage() {
  if (imageDisabled.value) return
  fileInputRef.value?.click?.()
}

function onFileChange(e) {
  const file = e.target.files?.[0]
  e.target.value = ''
  if (!file) return
  const check = validateDmImageFile(file)
  if (!check.ok) {
    ElMessage.warning(check.message)
    return
  }
  emit('send-image-file', file)
}
</script>

<template>
  <footer class="dm-composer">
    <!-- 权限限制提示 -->
    <div v-if="restrictionBanner" class="dm-composer__banner" role="status">
      {{ restrictionBanner }}
    </div>

    <!-- 失败重试条（保留原 clientMsgId） -->
    <div v-if="pendingRetry" class="dm-composer__retry" role="alert">
      <span class="dm-composer__retry-text">
        {{ pendingRetry.error || '发送失败，请重试' }}
      </span>
      <div class="dm-composer__retry-actions">
        <el-button
          size="small"
          type="primary"
          round
          :loading="sending || uploading"
          @click="emit('retry')"
        >
          <el-icon><RefreshRight /></el-icon>
          重试
        </el-button>
        <el-button
          size="small"
          text
          :disabled="sending || uploading"
          aria-label="取消重试"
          @click="emit('discard-retry')"
        >
          <el-icon><Close /></el-icon>
        </el-button>
      </div>
    </div>

    <div class="dm-composer__row">
      <input
        ref="fileInputRef"
        type="file"
        class="dm-file-input"
        accept="image/jpeg,image/png,image/webp,image/gif"
        @change="onFileChange"
      />
      <button
        type="button"
        class="dm-composer__tool"
        :disabled="imageDisabled"
        :title="canImage ? '发送图片（≤5MB）' : (restrictionBanner || '当前不可发送图片')"
        aria-label="发送图片"
        @click="triggerPickImage"
      >
        <el-icon><Picture /></el-icon>
      </button>

      <div class="dm-composer__input-wrap">
        <textarea
          ref="textareaRef"
          :value="draft"
          rows="1"
          class="dm-composer__textarea"
          :disabled="!canText || sending || uploading || Boolean(pendingRetry)"
          :placeholder="placeholderText"
          aria-label="私信输入框"
          @input="onInput"
          @keydown="onKeydown"
        ></textarea>
        <div class="dm-composer__meta">
          <span v-if="uploading" class="dm-composer__hint">图片上传中…</span>
          <span v-else-if="sending" class="dm-composer__hint">发送中…</span>
          <span v-else class="dm-composer__hint"></span>
          <span class="dm-composer__count" :class="{ 'is-over': isOverLimit }">
            {{ charCount }} / {{ DM_MAX_TEXT_LENGTH }}
          </span>
        </div>
      </div>

      <button
        type="button"
        class="dm-composer__send"
        :disabled="sendDisabled"
        aria-label="发送消息"
        @click="onSubmit"
      >
        <el-icon><Promotion /></el-icon>
        <span>发送</span>
      </button>
    </div>
  </footer>
</template>

<style scoped>
.dm-composer {
  flex-shrink: 0;
  border-top: 1px solid #e8eeec;
  background: #fff;
  padding: 10px 14px calc(10px + env(safe-area-inset-bottom));
}

.dm-composer__banner {
  margin-bottom: 8px;
  padding: 8px 12px;
  border-radius: 8px;
  background: rgba(230, 162, 60, 0.12);
  color: #7c5200;
  font-size: 12px;
  line-height: 1.5;
}

.dm-composer__retry {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
  padding: 8px 12px;
  border-radius: 8px;
  background: rgba(245, 108, 108, 0.1);
  color: #b42318;
  font-size: 12px;
}

.dm-composer__retry-text {
  min-width: 0;
  overflow-wrap: anywhere;
}

.dm-composer__retry-actions {
  display: flex;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}

.dm-composer__row {
  display: flex;
  align-items: flex-end;
  gap: 8px;
}

.dm-file-input {
  display: none;
}

.dm-composer__tool {
  flex-shrink: 0;
  width: 44px;
  height: 44px;
  border: 1px solid #e1e8e6;
  border-radius: 10px;
  background: #f8fbfa;
  color: var(--portal-text-secondary, #506260);
  font-size: 20px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.dm-composer__tool:hover:not(:disabled) {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary-light-5);
  background: rgba(8, 126, 112, 0.06);
}

.dm-composer__tool:disabled {
  cursor: not-allowed;
  opacity: 0.45;
}

.dm-composer__input-wrap {
  flex: 1;
  min-width: 0;
  border: 1px solid #dce4e2;
  border-radius: 12px;
  padding: 8px 12px 6px;
  background: #f9fbfa;
}

.dm-composer__input-wrap:focus-within {
  border-color: var(--el-color-primary);
  background: #fff;
}

.dm-composer__textarea {
  width: 100%;
  min-height: 24px;
  max-height: 132px;
  border: none;
  outline: none;
  resize: none;
  background: transparent;
  color: var(--portal-text-primary, #152e2d);
  font-size: 14px;
  line-height: 1.5;
  font-family: inherit;
  display: block;
}

.dm-composer__textarea:disabled {
  cursor: not-allowed;
  color: var(--portal-text-muted, #6a7c79);
}

.dm-composer__meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 4px;
  font-size: 11px;
  color: var(--portal-text-muted, #6a7c79);
}

.dm-composer__count.is-over {
  color: var(--el-color-danger);
  font-weight: 700;
}

.dm-composer__send {
  flex-shrink: 0;
  min-width: 72px;
  height: 44px;
  padding: 0 14px;
  border: none;
  border-radius: 10px;
  background: var(--el-color-primary);
  color: #fff;
  font-size: 14px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  cursor: pointer;
}

.dm-composer__send:hover:not(:disabled) {
  background: var(--el-color-primary-dark-2);
}

.dm-composer__send:disabled {
  background: #b7ccc8;
  cursor: not-allowed;
}

@media (max-width: 560px) {
  .dm-composer {
    padding: 8px 10px calc(8px + env(safe-area-inset-bottom));
  }
  .dm-composer__send {
    min-width: 52px;
    padding: 0 10px;
  }
  .dm-composer__send span {
    display: none;
  }
}
</style>
