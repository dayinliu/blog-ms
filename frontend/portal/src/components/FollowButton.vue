<script setup>
import { ref, computed } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { followUser, unfollowUser } from '@/api/interaction'
import { useAuthStore } from '@/stores/auth'

/**
 * 关注 / 取关按钮（幂等接口）。v-model:followed 同步外部状态；成功后 emit('change', followed)。
 * 未登录点击跳登录页（带 redirect）；本人目标自动隐藏。
 */
const props = defineProps({
  targetUserId: { type: [Number, String], required: true },
  followed: { type: Boolean, default: false },
  size: { type: String, default: 'default' }
})

const emit = defineEmits(['update:followed', 'change'])

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
const busy = ref(false)

const isSelf = computed(
  () => auth.isLoggedIn && Number(auth.user?.id) === Number(props.targetUserId)
)

async function toggle() {
  if (!auth.isLoggedIn) {
    ElMessage.warning('登录后即可关注感兴趣的作者')
    router.push({ path: '/login', query: { redirect: route.fullPath } })
    return
  }
  if (isSelf.value) return
  busy.value = true
  try {
    if (props.followed) {
      await unfollowUser(props.targetUserId)
      emit('update:followed', false)
      emit('change', false)
      ElMessage.success('已取消关注')
    } else {
      await followUser(props.targetUserId)
      emit('update:followed', true)
      emit('change', true)
      ElMessage.success('关注成功，可在「关注」动态里看到 TA 的文章')
    }
  } catch {
    /* 拦截器已提示 */
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <el-button
    v-if="!isSelf"
    :size="size"
    :type="followed ? 'default' : 'primary'"
    :plain="followed"
    round
    :loading="busy"
    class="follow-btn"
    :class="{ 'is-followed': followed }"
    @click="toggle"
  >
    {{ followed ? '已关注' : '+ 关注' }}
  </el-button>
</template>

<style scoped>
.follow-btn.is-followed {
  color: var(--portal-text-muted);
}
</style>
