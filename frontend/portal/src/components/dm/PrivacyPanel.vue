<script setup>
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getDmSettings, updateDmSettings, getDmBlocks, unblockUser } from '@/api/dm'
import { formatDateTime } from '@/utils/format'

const router = useRouter()

const POLICY_OPTIONS = [
  {
    value: 'ALL',
    title: '所有人',
    desc: '允许所有正常账号向你发起私信（未回复前折叠在陌生人消息中）'
  },
  {
    value: 'FOLLOWING_ONLY',
    title: '仅我关注的人',
    desc: '只有你当前关注的用户才能给你发送私信'
  },
  {
    value: 'NONE',
    title: '关闭私信',
    desc: '暂停接收所有新私信（包括已建立的历史会话）'
  }
]

const settingLoading = ref(false)
const savingPolicy = ref(false)
const receivePolicy = ref('ALL')

const blocksLoading = ref(false)
const loadingMore = ref(false)
const blocks = ref([])
const nextCursor = ref(null)
const hasMore = ref(false)
const unblockingId = ref('')

async function loadSettings() {
  settingLoading.value = true
  try {
    const data = await getDmSettings()
    receivePolicy.value = data?.receivePolicy || 'ALL'
  } catch {
    /* 拦截器已提示 */
  } finally {
    settingLoading.value = false
  }
}

async function onPolicyChange(nextPolicy) {
  const prev = receivePolicy.value
  if (nextPolicy === prev) return
  savingPolicy.value = true
  try {
    const data = await updateDmSettings(nextPolicy)
    receivePolicy.value = data?.receivePolicy || nextPolicy
    ElMessage.success('私信接收权限已更新')
  } catch {
    receivePolicy.value = prev
  } finally {
    savingPolicy.value = false
  }
}

async function loadBlocks({ append = false } = {}) {
  if (append) {
    if (!hasMore.value || !nextCursor.value || loadingMore.value) return
    loadingMore.value = true
  } else {
    blocksLoading.value = true
  }
  try {
    const data = await getDmBlocks({
      cursor: append ? nextCursor.value : undefined,
      size: 20
    })
    const list = Array.isArray(data?.list) ? data.list : []
    if (append) {
      const seen = new Set(blocks.value.map((item) => String(item.blockedId)))
      blocks.value = [...blocks.value, ...list.filter((item) => !seen.has(String(item.blockedId)))]
    } else {
      blocks.value = list
    }
    nextCursor.value = data?.nextCursor || null
    hasMore.value = Boolean(data?.hasMore)
  } catch {
    if (!append) {
      blocks.value = []
      nextCursor.value = null
      hasMore.value = false
    }
  } finally {
    blocksLoading.value = false
    loadingMore.value = false
  }
}

async function handleUnblock(item) {
  const targetId = String(item?.blockedId || '')
  if (!targetId) return
  const name = item?.blockedName || `用户 ${targetId}`
  try {
    await ElMessageBox.confirm(
      `解除拉黑后，${name} 将按你当前的私信隐私设置恢复交互能力（不会自动恢复历史关注）。`,
      '解除拉黑',
      {
        confirmButtonText: '解除拉黑',
        cancelButtonText: '取消',
        type: 'info'
      }
    )
  } catch {
    return
  }

  unblockingId.value = targetId
  try {
    await unblockUser(targetId)
    blocks.value = blocks.value.filter((b) => String(b.blockedId) !== targetId)
    ElMessage.success('已解除拉黑')
  } catch {
    /* 拦截器已提示 */
  } finally {
    unblockingId.value = ''
  }
}

function goUserProfile(id) {
  if (!id) return
  router.push(`/user/${id}`)
}

onMounted(() => {
  loadSettings()
  loadBlocks()
})
</script>

<template>
  <div class="privacy-panel">
    <!-- 接收隐私三档切换 -->
    <div v-loading="settingLoading || savingPolicy" class="privacy-section">
      <div class="privacy-section__head">
        <h4 class="privacy-section__title">谁可以给我发私信</h4>
        <span class="privacy-section__hint">修改后对后续新消息立即生效</span>
      </div>

      <div class="policy-list" role="radiogroup" aria-label="私信接收权限">
        <button
          v-for="opt in POLICY_OPTIONS"
          :key="opt.value"
          type="button"
          role="radio"
          :aria-checked="receivePolicy === opt.value"
          :disabled="savingPolicy || settingLoading"
          class="policy-option"
          :class="{ 'is-active': receivePolicy === opt.value }"
          @click="onPolicyChange(opt.value)"
        >
          <span class="policy-option__radio" aria-hidden="true"></span>
          <span class="policy-option__content">
            <span class="policy-option__title">{{ opt.title }}</span>
            <span class="policy-option__desc">{{ opt.desc }}</span>
          </span>
        </button>
      </div>
    </div>

    <!-- 黑名单管理 -->
    <div v-loading="blocksLoading" class="privacy-section privacy-section--blocks">
      <div class="privacy-section__head">
        <h4 class="privacy-section__title">黑名单</h4>
        <span class="privacy-section__hint">拉黑后双方均不可互发私信或关注</span>
      </div>

      <div v-if="blocks.length" class="block-list">
        <div v-for="item in blocks" :key="item.blockedId" class="block-item">
          <button
            type="button"
            class="block-item__user"
            @click="goUserProfile(item.blockedId)"
          >
            <el-avatar :size="38" :src="item.blockedAvatar || undefined">
              {{ (item.blockedName || 'U').slice(0, 1).toUpperCase() }}
            </el-avatar>
            <span class="block-item__meta">
              <span class="block-item__name">{{ item.blockedName || `用户 ${item.blockedId}` }}</span>
              <span v-if="item.createdAt" class="block-item__time">
                拉黑于 {{ formatDateTime(item.createdAt) }}
              </span>
            </span>
          </button>
          <el-button
            size="small"
            plain
            round
            class="block-item__btn"
            :loading="unblockingId === String(item.blockedId)"
            @click="handleUnblock(item)"
          >
            解除拉黑
          </el-button>
        </div>

        <div v-if="hasMore" class="block-more">
          <el-button
            text
            type="primary"
            :loading="loadingMore"
            @click="loadBlocks({ append: true })"
          >
            加载更多
          </el-button>
        </div>
      </div>

      <el-empty
        v-else-if="!blocksLoading"
        description="黑名单为空"
        :image-size="60"
      />
    </div>
  </div>
</template>

<style scoped>
.privacy-panel {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.privacy-section__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 6px 12px;
  margin-bottom: 12px;
}

.privacy-section__title {
  margin: 0;
  font-size: 14px;
  font-weight: 700;
  color: var(--portal-text-primary, #152e2d);
}

.privacy-section__hint {
  font-size: 12px;
  color: var(--portal-text-muted, #6a7c79);
}

.policy-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.policy-option {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  width: 100%;
  min-height: 44px;
  padding: 12px 14px;
  border: 1px solid #e4ebe9;
  border-radius: 10px;
  background: #fff;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background 0.15s ease;
}

.policy-option:hover:not(:disabled) {
  border-color: var(--el-color-primary-light-5);
  background: rgba(8, 126, 112, 0.03);
}

.policy-option.is-active {
  border-color: var(--el-color-primary);
  background: rgba(8, 126, 112, 0.06);
}

.policy-option:disabled {
  cursor: not-allowed;
  opacity: 0.72;
}

.policy-option__radio {
  flex-shrink: 0;
  width: 16px;
  height: 16px;
  margin-top: 2px;
  border-radius: 50%;
  border: 2px solid #bac8c5;
  position: relative;
}

.policy-option.is-active .policy-option__radio {
  border-color: var(--el-color-primary);
}

.policy-option.is-active .policy-option__radio::after {
  content: '';
  position: absolute;
  inset: 3px;
  border-radius: 50%;
  background: var(--el-color-primary);
}

.policy-option__content {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.policy-option__title {
  font-size: 14px;
  font-weight: 600;
  color: var(--portal-text-primary, #152e2d);
}

.policy-option__desc {
  font-size: 12px;
  line-height: 1.5;
  color: var(--portal-text-muted, #6a7c79);
}

.privacy-section--blocks {
  padding-top: 16px;
  border-top: 1px dashed var(--el-border-color-lighter, #e4e7ed);
}

.block-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.block-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
  border: 1px solid #e8eeec;
  border-radius: 10px;
  background: #fff;
}

.block-item__user {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 1;
  border: none;
  background: transparent;
  padding: 0;
  text-align: left;
  cursor: pointer;
}

.block-item__meta {
  display: flex;
  flex-direction: column;
  min-width: 0;
  gap: 2px;
}

.block-item__name {
  font-size: 14px;
  font-weight: 600;
  color: var(--portal-text-primary, #152e2d);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.block-item__time {
  font-size: 12px;
  color: var(--portal-text-muted, #6a7c79);
}

.block-item__btn {
  flex-shrink: 0;
  min-height: 36px;
}

.block-more {
  display: flex;
  justify-content: center;
  padding-top: 6px;
}

@media (max-width: 560px) {
  .block-item__btn {
    min-height: 44px;
  }
}
</style>
