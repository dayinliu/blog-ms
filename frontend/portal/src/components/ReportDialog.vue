<script setup>
import { reactive, ref, computed } from 'vue'
import { ElMessage } from 'element-plus'
import { submitReport } from '@/api/interaction'

import { normalizeReportTargetId } from '@/utils/dm'

/**
 * 举报弹窗：文章 / 评论 / 私信消息通用。
 * v-model 控制显隐；props 传 {targetType, targetId, targetLabel}；成功后 emit('reported')。
 */
const props = defineProps({
  modelValue: { type: Boolean, default: false },
  targetType: { type: String, required: true }, // ARTICLE | COMMENT | MESSAGE
  targetId: { type: [Number, String], default: null },
  targetLabel: { type: String, default: '' }
})

const emit = defineEmits(['update:modelValue', 'reported'])

const REASONS = [
  { value: 'SPAM', label: '垃圾营销 / 广告刷屏' },
  { value: 'ABUSE', label: '辱骂攻击 / 人身攻击' },
  { value: 'ILLEGAL', label: '违法违规内容' },
  { value: 'PLAGIARISM', label: '抄袭 / 未授权转载' },
  { value: 'OTHER', label: '其他问题' }
]

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v)
})

const formRef = ref(null)
const submitting = ref(false)
const form = reactive({ reasonType: '', reasonDetail: '' })

const rules = {
  reasonType: [{ required: true, message: '请选择举报理由', trigger: 'change' }],
  reasonDetail: [{ max: 200, message: '补充说明最多 200 字', trigger: 'blur' }]
}

const targetText = computed(() => {
  const label = (props.targetLabel || '').slice(0, 30)
  const suffix = (props.targetLabel || '').length > 30 ? '…' : ''
  if (props.targetType === 'ARTICLE') return `文章：${label}${suffix}`
  if (props.targetType === 'MESSAGE') return label ? `私信消息：${label}${suffix}` : '私信消息'
  return `评论：${label}${suffix}`
})

async function onSubmit() {
  const valid = await formRef.value.validate().catch(() => false)
  if (!valid) return
  submitting.value = true
  try {
    await submitReport({
      targetType: props.targetType,
      targetId: normalizeReportTargetId(props.targetId),
      reasonType: form.reasonType,
      reasonDetail: (form.reasonDetail || '').trim() || undefined
    })
    ElMessage.success('举报已提交，管理员会尽快核实处理')
    visible.value = false
    emit('reported')
  } catch {
    /* 拦截器已提示（重复举报 40901 等） */
  } finally {
    submitting.value = false
  }
}

function onOpen() {
  form.reasonType = ''
  form.reasonDetail = ''
  formRef.value?.clearValidate?.()
}
</script>

<template>
  <el-dialog
    v-model="visible"
    title="提交举报"
    width="440px"
    @open="onOpen"
  >
    <div class="report-target">{{ targetText }}</div>
    <el-form ref="formRef" :model="form" :rules="rules" label-position="top">
      <el-form-item label="举报理由" prop="reasonType">
        <el-select v-model="form.reasonType" placeholder="请选择举报理由" style="width: 100%">
          <el-option v-for="r in REASONS" :key="r.value" :label="r.label" :value="r.value" />
        </el-select>
      </el-form-item>
      <el-form-item label="补充说明（可选）" prop="reasonDetail">
        <el-input
          v-model="form.reasonDetail"
          type="textarea"
          :rows="3"
          maxlength="200"
          show-word-limit
          placeholder="补充问题描述，帮助管理员更快核实"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="onSubmit">提交举报</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.report-target {
  padding: 10px 12px;
  margin-bottom: 16px;
  background: var(--el-fill-color-lighter);
  border-radius: 6px;
  font-size: 13px;
  color: var(--portal-text-secondary);
  word-break: break-all;
}
</style>
