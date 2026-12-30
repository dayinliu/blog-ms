<script setup>
import { computed, ref, watch } from 'vue'
import { ClickOutside as vClickOutside } from 'element-plus'
import { Close } from '@element-plus/icons-vue'
import { DM_EMOJIS, DM_STICKER_PACKS } from '@/utils/dmEmoji'

const props = defineProps({
  disabled: Boolean,
  canImage: Boolean
})
const emit = defineEmits(['insert', 'send-sticker'])
const open = ref(false)
const stickers = ref(false)
const trigger = ref(null)
const PACK_STORAGE_KEY = 'dm_sticker_pack'

function savedPackId() {
  try {
    const saved = sessionStorage.getItem(PACK_STORAGE_KEY)
    if (DM_STICKER_PACKS.some(pack => pack.id === saved)) return saved
  } catch {
    // 非浏览器或禁用存储时回退默认系列
  }
  return DM_STICKER_PACKS[0].id
}

const activePackId = ref(savedPackId())
const activePack = computed(() =>
  DM_STICKER_PACKS.find(pack => pack.id === activePackId.value) || DM_STICKER_PACKS[0]
)

function selectPack(id) {
  if (!DM_STICKER_PACKS.some(pack => pack.id === id)) return
  activePackId.value = id
  try {
    sessionStorage.setItem(PACK_STORAGE_KEY, id)
  } catch {
    // 存储不可用时仅保留内存状态
  }
}

function close() {
  open.value = false
}

function dismiss() {
  close()
  trigger.value?.focus({ preventScroll: true })
}

function sendSticker(id) {
  if (props.disabled || !props.canImage) return
  close()
  emit('send-sticker', id)
}

watch(() => props.disabled, close)
defineExpose({ close })
</script>

<template>
  <div v-click-outside="close" class="dm-picker" @keydown.esc.stop="dismiss">
    <button
      ref="trigger"
      type="button"
      class="dm-picker__trigger"
      aria-label="选择表情"
      title="选择表情"
      :aria-expanded="open"
      :disabled="disabled"
      @click="open = !open"
    >
      <svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" aria-hidden="true">
        <circle cx="12" cy="12" r="9.25" />
        <path d="M8.5 14a4 4 0 0 0 7 0M9 9.5v.5m6-.5v.5" />
      </svg>
    </button>

    <section v-if="open" class="dm-picker__panel" :class="{ 'dm-picker__panel--stickers': stickers }" aria-label="表情面板">
      <div class="dm-picker__tabs">
        <button type="button" :aria-pressed="!stickers" @click="stickers = false">表情</button>
        <button type="button" :aria-pressed="stickers" @click="stickers = true">表情包</button>
        <button type="button" class="dm-picker__close" aria-label="关闭表情面板" @click="dismiss">
          <el-icon><Close /></el-icon>
        </button>
      </div>
      <div v-if="!stickers" class="dm-picker__grid">
        <button
          v-for="[emoji, label] in DM_EMOJIS"
          :key="emoji"
          type="button"
          :aria-label="label"
          :title="label"
          @click="emit('insert', emoji)"
        >{{ emoji }}</button>
      </div>
      <template v-else>
        <div class="dm-picker__packs" role="group" aria-label="表情包系列">
          <button
            v-for="pack in DM_STICKER_PACKS"
            :key="pack.id"
            type="button"
            :aria-label="'切换表情包：' + pack.name"
            :title="pack.name"
            :aria-pressed="activePackId === pack.id"
            @click="selectPack(pack.id)"
          ><img :src="pack.coverUrl" :alt="pack.name" draggable="false" /></button>
        </div>
        <p class="dm-picker__hint" role="status">
          {{ canImage ? activePack.name + ' · 点按直接发送' : '对方回复或关注你后可发送表情包' }}
        </p>
        <div class="dm-picker__grid dm-picker__stickers">
          <button
            v-for="{ id, label, url } in activePack.stickers"
            :key="id"
            type="button"
            :disabled="!canImage"
            :title="label"
            :aria-label="'发送表情包：' + label"
            @click="sendSticker(id)"
          ><img :src="url" :alt="label" draggable="false" /></button>
        </div>
      </template>
    </section>
  </div>
</template>

<style scoped>
.dm-picker button {
  display: grid;
  place-items: center;
  border: 0;
  border-radius: 9px;
  padding: 0;
  background: transparent;
  color: var(--portal-text-secondary, #506260);
  cursor: pointer;
}

.dm-picker button:disabled {
  opacity: .5;
  cursor: not-allowed;
}

.dm-picker .dm-picker__trigger {
  width: 44px;
  height: 44px;
  border: 1px solid #e1e8e6;
  background: #f8fbfa;
}

.dm-picker button:hover:not(:disabled),
.dm-picker button[aria-pressed="true"],
.dm-picker button[aria-expanded="true"] {
  background: #e3f5f0;
  color: var(--el-color-primary);
}

.dm-picker__panel {
  position: absolute;
  z-index: 5;
  bottom: calc(100% + 6px);
  left: 8px;
  width: min(372px, 100% - 16px);
  max-height: min(365px, 48dvh);
  /* 短屏为多行草稿及权限提示预留高度，面板内部滚动。 */
  max-height: min(365px, 48dvh, 100cqh - 248px);
  overflow-y: auto;
  overscroll-behavior: contain;
  background: #fff;
  border: 1px solid #dce8e5;
  border-radius: 16px;
  box-shadow: 0 6px 24px rgba(16, 52, 46, .13);
}

.dm-picker__tabs {
  position: sticky;
  top: 0;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 9px 12px;
  border-bottom: 1px solid #edf2f0;
  background: #fff;
}

.dm-picker__tabs button {
  height: 34px;
  padding: 0 14px;
  font-size: 14px;
  font-weight: 600;
}

.dm-picker__tabs .dm-picker__close {
  margin-left: auto;
  width: 34px;
  padding: 0;
  font-size: 18px;
}

.dm-picker__grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(41px, 1fr));
  padding: 8px;
}

.dm-picker__grid button {
  min-height: 44px;
  font: 25px/1 "Apple Color Emoji", "Segoe UI Emoji", "Noto Color Emoji", sans-serif;
}

.dm-picker__panel--stickers {
  max-height: min(430px, 56dvh, 100cqh - 200px);
}

.dm-picker__packs {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 10px 12px 0;
}

.dm-picker__packs button {
  flex: 1 1 0;
  min-width: 0;
  max-width: 48px;
  aspect-ratio: 1 / 1;
  border: 1px solid #dce8e5;
}

.dm-picker__packs button[aria-pressed="true"] {
  border-color: var(--el-color-primary, #0d9488);
  box-shadow: 0 0 0 1px var(--el-color-primary, #0d9488);
}

.dm-picker__packs img {
  width: 100%;
  height: 100%;
  object-fit: contain;
  box-sizing: border-box;
  padding: 2px;
}

.dm-picker__hint {
  margin: 8px 12px 0;
  font-size: 12px;
  line-height: 1.4;
  color: var(--portal-text-muted, #6a7c79);
}

.dm-picker__stickers {
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 4px;
}

.dm-picker__stickers button {
  min-width: 0;
}

.dm-picker__stickers img {
  width: min(76px, 20vw);
  max-width: 100%;
  aspect-ratio: 1 / 1;
  object-fit: contain;
  padding: 2px;
  box-sizing: border-box;
}
</style>
