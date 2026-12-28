<template>
  <el-dialog v-model="visible" title="修改管理员密码" width="min(440px, 92vw)"
    :close-on-click-modal="false" :close-on-press-escape="!saving" :show-close="!saving"
    destroy-on-close @closed="reset">
    <el-form label-position="top" @submit.prevent="submit">
      <el-form-item label="当前密码">
        <el-input v-model="current" type="password" autocomplete="current-password" show-password />
      </el-form-item>
      <el-form-item label="新密码（至少 15 个字符）">
        <el-input v-model="next" type="password" autocomplete="new-password" show-password />
      </el-form-item>
      <el-form-item label="确认新密码">
        <el-input v-model="confirm" type="password" autocomplete="new-password" show-password />
      </el-form-item>
      <p>保存后，所有设备上的旧登录将失效。</p>
      <el-button :disabled="saving" @click="visible = false">取消</el-button>
      <el-button type="primary" native-type="submit" :loading="saving">保存并重新登录</el-button>
    </el-form>
  </el-dialog>
</template>

<script setup>
import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import request from '@/api/request'

const visible = defineModel({ type: Boolean })
const emit = defineEmits(['changed'])
const current = ref('')
const next = ref('')
const confirm = ref('')
const saving = ref(false)

function reset() {
  current.value = next.value = confirm.value = ''
}

async function submit() {
  if (saving.value) return
  if (!current.value) return ElMessage.warning('请输入当前密码')
  if (Array.from(next.value).length < 15 || new TextEncoder().encode(next.value).length > 72) {
    return ElMessage.warning('新密码至少 15 个字符，且不超过 72 个 UTF-8 字节')
  }
  if (next.value !== confirm.value) return ElMessage.warning('两次输入的新密码不一致')
  if (current.value === next.value) return ElMessage.warning('请使用不同的新密码')
  saving.value = true
  try {
    await request.put('/api/v1/user/admin/password', {
      currentPassword: current.value,
      newPassword: next.value
    })
    reset()
    visible.value = false
    ElMessage.success('密码已修改，请重新登录')
    emit('changed')
  } catch {
    // 请求拦截器已经显示错误，避免记录包含密码的请求对象。
    current.value = ''
  } finally {
    saving.value = false
  }
}
</script>
