<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getMe, updateMe } from '@/api/user'
import { formatDateTime } from '@/utils/format'
import { useAuthStore } from '@/stores/auth'
import ImageUploader from '@/components/ImageUploader.vue'
import PrivacyPanel from '@/components/dm/PrivacyPanel.vue'

const router = useRouter()
const auth = useAuthStore()

/* ---- 个人资料 ---- */
const profileLoading = ref(false)
const saving = ref(false)
const serverUser = ref(null)

const profileFormRef = ref(null)
const profileForm = reactive({
  nickname: '',
  avatarUrl: '',
  bio: ''
})

const profileRules = {
  nickname: [{ max: 20, message: '昵称最多 20 字', trigger: 'blur' }],
  bio: [{ max: 200, message: '简介最多 200 字', trigger: 'blur' }]
}

async function loadProfile() {
  profileLoading.value = true
  try {
    const user = await getMe()
    serverUser.value = user
    auth.updateUser(user)
    profileForm.nickname = user?.nickname || ''
    profileForm.avatarUrl = user?.avatarUrl || ''
    profileForm.bio = user?.bio || ''
  } catch {
    /* 拦截器已提示 */
  } finally {
    profileLoading.value = false
  }
}

async function saveProfile() {
  const valid = await profileFormRef.value.validate().catch(() => false)
  if (!valid) return
  saving.value = true
  try {
    const updated = await updateMe({
      nickname: profileForm.nickname.trim(),
      // 空串直接传 ""：后端按空值清空头像；传 undefined 会被忽略导致头像无法清空
      avatarUrl: profileForm.avatarUrl.trim(),
      bio: profileForm.bio.trim()
    })
    serverUser.value = updated
    auth.updateUser(updated)
    ElMessage.success('资料已保存')
  } catch {
    /* 拦截器已提示 */
  } finally {
    saving.value = false
  }
}

const roleText = computed(() =>
  serverUser.value?.role === 'ADMIN' || auth.isAdmin ? '管理员' : '普通用户'
)

async function confirmLogout() {
  try {
    await ElMessageBox.confirm('确定退出登录吗？', '退出登录', {
      type: 'warning',
      confirmButtonText: '退出',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  auth.logout()
  ElMessage.success('已退出登录')
  router.push('/')
}

onMounted(() => {
  loadProfile()
})
</script>

<template>
  <div class="portal-container">
    <div class="me-layout">
      <!-- 左：资料预览与快捷入口 -->
      <section class="yx-card me-side">
        <header class="yx-card__header">
          <h3 class="yx-card__title">我的账号</h3>
          <el-button link type="danger" size="small" @click="confirmLogout">退出登录</el-button>
        </header>

        <div v-loading="profileLoading" class="me-side__body">
          <div class="me-side__top">
            <el-avatar :size="64" class="me-side__avatar" :src="profileForm.avatarUrl || serverUser?.avatarUrl || undefined">
              {{ (serverUser?.nickname || serverUser?.username || 'U').slice(0, 1).toUpperCase() }}
            </el-avatar>
            <div class="me-side__id">
              <div class="me-side__name">
                {{ serverUser?.nickname || serverUser?.username || '-' }}
              </div>
              <div class="me-side__tags">
                <el-tag size="small" effect="plain" round>{{ serverUser?.username }}</el-tag>
                <el-tag
                  size="small"
                  :type="roleText === '管理员' ? 'danger' : 'info'"
                  effect="plain"
                  round
                >
                  {{ roleText }}
                </el-tag>
              </div>
              <div v-if="serverUser?.createdAt" class="me-side__joined">
                加入于 {{ formatDateTime(serverUser.createdAt) }}
              </div>
            </div>
          </div>

          <div class="me-side__links">
            <button class="me-link" type="button" @click="router.push(`/user/${serverUser?.id}`)">
              <span>我的主页</span>
              <span class="me-link__arrow">→</span>
            </button>
            <button class="me-link" type="button" @click="router.push('/creator')">
              <span>创作者中心</span>
              <span class="me-link__arrow">→</span>
            </button>
            <button class="me-link" type="button" @click="router.push('/messages')">
              <span>我的私信</span>
              <span class="me-link__arrow">→</span>
            </button>
            <button class="me-link" type="button" @click="router.push('/notifications')">
              <span>消息通知</span>
              <span class="me-link__arrow">→</span>
            </button>
          </div>
        </div>
      </section>

      <!-- 右：资料编辑 + 私信与黑名单 -->
      <div class="me-main">
        <section class="yx-card me-form">
          <header class="yx-card__header">
            <h3 class="yx-card__title">个人设置</h3>
          </header>

          <div v-loading="profileLoading" class="me-form__body">
            <el-form
              ref="profileFormRef"
              :model="profileForm"
              :rules="profileRules"
              label-position="top"
            >
              <el-form-item label="头像">
                <ImageUploader
                  v-model="profileForm.avatarUrl"
                  shape="circle"
                  :width="88"
                  :height="88"
                  tip="点击上传头像（jpg/png/webp/gif，≤5MB）"
                />
              </el-form-item>
              <el-form-item label="昵称" prop="nickname">
                <el-input v-model="profileForm.nickname" placeholder="展示昵称" maxlength="20" />
              </el-form-item>
              <el-form-item label="个人简介" prop="bio">
                <el-input
                  v-model="profileForm.bio"
                  type="textarea"
                  :rows="4"
                  maxlength="200"
                  show-word-limit
                  placeholder="介绍一下自己吧"
                />
              </el-form-item>
              <el-form-item>
                <el-button type="primary" round :loading="saving" @click="saveProfile">保存资料</el-button>
              </el-form-item>
            </el-form>
          </div>
        </section>

        <section class="yx-card me-privacy">
          <header class="yx-card__header">
            <h3 class="yx-card__title">私信与黑名单</h3>
            <el-button link type="primary" size="small" @click="router.push('/messages')">
              进入私信中心
            </el-button>
          </header>
          <div class="me-form__body">
            <PrivacyPanel />
          </div>
        </section>
      </div>
    </div>
  </div>
</template>

<style scoped>
.me-layout {
  --yx-line: #e8eeec;
  --yx-tint: rgba(8, 126, 112, 0.06);
  display: flex;
  gap: 18px;
  align-items: flex-start;
  max-width: 1000px;
  margin: 0 auto;
}

.yx-card {
  background: var(--portal-card-bg, #fff);
  border: 1px solid var(--yx-line);
  border-radius: 14px;
  overflow: hidden;
}

.yx-card__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 15px 22px;
  border-bottom: 1px solid var(--yx-line);
  background: var(--yx-tint);
}

.yx-card__title {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  color: var(--portal-text-primary, #2e3135);
}

.me-side {
  width: 320px;
  flex-shrink: 0;
}

.me-side__body {
  padding: 22px;
}

.me-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.me-form {
  width: 100%;
  min-width: 0;
}

.me-form__body {
  padding: 22px;
}

.me-side__top {
  display: flex;
  gap: 16px;
  align-items: center;
}

.me-side__avatar {
  flex-shrink: 0;
  background: var(--el-color-primary-light-8);
  color: var(--el-color-primary);
  font-size: 24px;
  border: 2px solid #fff;
  box-shadow: 0 0 0 2px var(--el-color-primary-light-7);
}

.me-side__id {
  min-width: 0;
}

.me-side__name {
  font-size: 18px;
  font-weight: 700;
  margin-bottom: 6px;
  color: var(--portal-text-primary, #2e3135);
  overflow-wrap: anywhere;
}

.me-side__tags {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}

.me-side__joined {
  margin-top: 6px;
  font-size: 12px;
  color: var(--portal-text-muted, #8a8f99);
}

.me-side__links {
  margin-top: 18px;
  padding-top: 14px;
  border-top: 1px dashed var(--el-border-color-lighter, #e4e7ed);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.me-link {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  width: 100%;
  padding: 11px 14px;
  border: 1px solid var(--yx-line);
  border-radius: 10px;
  background: #fff;
  font-size: 14px;
  font-weight: 500;
  color: var(--portal-text-secondary, #5b5c60);
  cursor: pointer;
  transition: all 0.15s ease;
  font-family: inherit;
}

.me-link:hover {
  color: var(--el-color-primary);
  border-color: var(--el-color-primary-light-7);
  background: var(--yx-tint);
}

.me-link__arrow {
  font-size: 13px;
  transition: transform 0.15s ease;
}

.me-link:hover .me-link__arrow {
  transform: translateX(3px);
}

@media (max-width: 900px) {
  .me-layout {
    flex-direction: column;
  }
  .me-side,
  .me-main {
    width: 100%;
  }
}
</style>
