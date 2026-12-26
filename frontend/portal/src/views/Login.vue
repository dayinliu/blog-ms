<script setup>
import { ref, reactive, computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { login } from '@/api/user'
import { useAuthStore } from '@/stores/auth'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()

const formRef = ref(null)
const loading = ref(false)
const form = reactive({
  username: '',
  password: ''
})

const rules = {
  username: [{ required: true, message: '请输入用户名', trigger: 'blur' }],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, message: '密码至少 6 位', trigger: 'blur' }
  ]
}

/** 仅接受站内路径，防开放重定向 */
const redirectTarget = computed(() => {
  const r = route.query.redirect
  if (typeof r === 'string' && r.startsWith('/') && !r.startsWith('//')) return r
  return '/'
})

async function onSubmit() {
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return
  loading.value = true
  try {
    const data = await login({ username: form.username.trim(), password: form.password })
    auth.setAuth(data.token, data.user)
    ElMessage.success(`欢迎回来，${data.user?.nickname || data.user?.username || '朋友'}`)
    router.push(redirectTarget.value)
  } catch {
    /* 拦截器已提示 */
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="portal-container">
    <div class="auth-wrap">
      <el-card class="auth-card" shadow="never" :body-style="{ padding: '34px 32px 28px' }">
        <div class="auth-brand">
          <span class="auth-brand__dot"></span>
          云栖小筑
        </div>
        <h1 class="auth-title">欢迎回来</h1>
        <p class="auth-subtitle">登录后可以发表评论、接收站内通知</p>

        <el-form ref="formRef" :model="form" :rules="rules" label-position="top" size="large">
          <el-form-item label="用户名" prop="username">
            <el-input v-model="form.username" placeholder="请输入用户名" autocomplete="username" />
          </el-form-item>
          <el-form-item label="密码" prop="password">
            <el-input
              v-model="form.password"
              type="password"
              placeholder="请输入密码"
              show-password
              autocomplete="current-password"
              @keyup.enter="onSubmit"
            />
          </el-form-item>
          <el-form-item>
            <el-button class="auth-actions" type="primary" round :loading="loading" @click="onSubmit">
              登 录
            </el-button>
          </el-form-item>
        </el-form>

        <div class="auth-footer">
          还没有账号？
          <RouterLink :to="{ path: '/register', query: route.query }">立即注册</RouterLink>
        </div>
      </el-card>
    </div>
  </div>
</template>

<style scoped>
.auth-wrap {
  max-width: 440px;
  margin: 48px auto 0;
}

.auth-card {
  position: relative;
  border: 1px solid #e8eeec;
  border-radius: 14px;
  overflow: hidden;
}

.auth-card :deep(.el-card__body) {
  position: relative;
}

.auth-card::before {
  content: '';
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 5px;
  background: linear-gradient(90deg, var(--el-color-primary), rgba(8, 126, 112, 0.35));
}

.auth-card::after {
  content: '';
  position: absolute;
  top: -70px;
  right: -70px;
  width: 190px;
  height: 190px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(8, 126, 112, 0.08), transparent 65%);
  pointer-events: none;
}

.auth-brand {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  font-size: 14px;
  font-weight: 600;
  letter-spacing: 3px;
  color: var(--el-color-primary);
}

.auth-brand__dot {
  width: 10px;
  height: 10px;
  border-radius: 4px;
  background: var(--el-color-primary);
}

.auth-title {
  text-align: center;
  font-family: 'Noto Serif SC', 'Source Han Serif SC', 'Songti SC', 'STSong', 'SimSun', Georgia, serif;
  font-size: 24px;
  font-weight: 700;
  margin: 14px 0 6px;
  letter-spacing: 2px;
  color: var(--portal-text-primary, #2e3135);
}

.auth-subtitle {
  text-align: center;
  font-size: 13px;
  color: var(--portal-text-muted, #8a8f99);
  margin: 0 0 26px;
}

.auth-actions {
  width: 100%;
  letter-spacing: 8px;
}

.auth-footer {
  text-align: center;
  margin-top: 18px;
  font-size: 14px;
  color: var(--portal-text-muted, #8a8f99);
}

.auth-footer a {
  color: var(--el-color-primary);
  text-decoration: none;
  margin-left: 4px;
  font-weight: 500;
}

.auth-footer a:hover {
  opacity: 0.8;
}
</style>
