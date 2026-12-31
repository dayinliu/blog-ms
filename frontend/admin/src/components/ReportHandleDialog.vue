<template>
  <el-dialog
    :model-value="visible"
    title="处置举报"
    width="min(560px, 94vw)"
    :close-on-click-modal="false"
    @update:model-value="(v) => emit('update:visible', v)"
    @closed="resetForm"
  >
    <div v-if="report" class="report-brief">
      <div class="brief-row">
        <span class="brief-label">举报类型</span>
        <el-tag :type="targetTypeTag(report.targetType)" size="small">
          {{ targetTypeText(report.targetType) }}
        </el-tag>
        <span class="brief-label brief-gap">理由</span>
        <el-tag type="danger" size="small" effect="plain">
          {{ reasonTypeText(report.reasonType) }}
        </el-tag>
      </div>
      <div v-if="report.targetTitle" class="brief-row">
        <span class="brief-label">被举报{{ targetTypeText(report.targetType) }}内容</span>
        <span class="brief-value">{{ report.targetTitle }}</span>
      </div>
      <div v-if="report.targetSnippet" class="brief-row">
        <span class="brief-label">内容摘要</span>
        <span class="brief-value">{{ report.targetSnippet }}</span>
      </div>
      <div class="brief-row">
        <span class="brief-label">被举报作者</span>
        <span class="brief-value">{{ report.targetAuthorName || `用户#${report.targetAuthorId}` }}</span>
        <span class="brief-label brief-gap">举报人</span>
        <span class="brief-value">{{ report.reporterName || `用户#${report.reporterId}` }}</span>
      </div>
      <div v-if="report.reasonDetail" class="brief-row">
        <span class="brief-label">举报说明</span>
        <span class="brief-value">{{ report.reasonDetail }}</span>
      </div>
    </div>

    <el-form label-width="88px" @submit.prevent>
      <el-form-item label="处置方式">
        <el-radio-group v-model="form.action" class="action-group">
          <el-radio
            v-for="opt in actionOptions"
            :key="opt.value"
            :value="opt.value"
            border
            class="action-radio"
          >
            {{ opt.label }}
          </el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="处理备注">
        <el-input
          v-model="form.note"
          type="textarea"
          :rows="3"
          maxlength="200"
          show-word-limit
          placeholder="选填：记录处置依据，将随处置结果一并保存"
        />
      </el-form-item>
    </el-form>

    <el-alert
      v-if="selectedAction"
      :title="actionHint"
      type="warning"
      :closable="false"
      show-icon
      class="action-alert"
    />

    <template #footer>
      <el-button @click="emit('update:visible', false)">取消</el-button>
      <el-button type="primary" :loading="submitting" @click="submit">提交处置</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { handleReport } from '@/api/admin'
import { targetTypeText, targetTypeTag } from '@/utils/targetType'

const props = defineProps({
  visible: { type: Boolean, default: false },
  report: { type: Object, default: null }
})

const emit = defineEmits(['update:visible', 'handled'])

const submitting = ref(false)
const form = reactive({ action: '', note: '' })

/** 处置方式按举报目标类型展示（契约 v2.0 §3.7 action 白名单） */
const actionOptions = computed(() => {
  const type = props.report?.targetType
  // 私信举报：契约仅允许三个无内容处置动作，绝不出现 HIDE_COMMENT / HIDE_AND_BAN 等
  if (type === 'MESSAGE') {
    return [
      { value: 'DISMISS', label: '忽略举报', hint: '内容无违规，忽略该举报并关闭举报单' },
      { value: 'BAN_USER', label: '封禁作者', hint: '封禁被举报私信作者账号，禁止其登录与发言' },
      { value: 'NONE', label: '仅记录备注', hint: '不做处置动作，仅保存处理备注并关闭举报单' }
    ]
  }
  const isArticle = type === 'ARTICLE'
  return isArticle
    ? [
        { value: 'DISMISS', label: '忽略举报', hint: '内容无违规，忽略该举报并关闭举报单' },
        { value: 'TAKEDOWN_ARTICLE', label: '下架文章', hint: '将违规文章移出列表与搜索，并通知作者' },
        { value: 'BAN_USER', label: '封禁作者', hint: '封禁被举报文章作者账号，禁止其登录与发文' },
        {
          value: 'TAKEDOWN_AND_BAN',
          label: '下架文章并封禁作者',
          hint: '下架违规文章，同时封禁作者账号'
        },
        { value: 'NONE', label: '仅记录备注', hint: '不做处置动作，仅保存处理备注并关闭举报单' }
      ]
    : [
        { value: 'DISMISS', label: '忽略举报', hint: '内容无违规，忽略该举报并关闭举报单' },
        { value: 'HIDE_COMMENT', label: '隐藏评论', hint: '将违规评论隐藏（前台不可见），并通知作者' },
        { value: 'BAN_USER', label: '封禁作者', hint: '封禁被举报评论作者账号，禁止其登录与发言' },
        {
          value: 'HIDE_AND_BAN',
          label: '隐藏评论并封禁作者',
          hint: '隐藏违规评论，同时封禁作者账号'
        },
        { value: 'NONE', label: '仅记录备注', hint: '不做处置动作，仅保存处理备注并关闭举报单' }
      ]
})

const selectedAction = computed(() =>
  actionOptions.value.find((opt) => opt.value === form.action)
)

const actionHint = computed(() => selectedAction.value?.hint || '')

watch(
  () => props.visible,
  (v) => {
    if (v) resetForm()
  }
)

function resetForm() {
  form.action = ''
  form.note = ''
}

function reasonTypeText(type) {
  return (
    {
      SPAM: '垃圾营销',
      ABUSE: '辱骂攻击',
      ILLEGAL: '违法违规',
      PLAGIARISM: '抄袭搬运',
      OTHER: '其他'
    }[type] || type || '-'
  )
}

async function submit() {
  if (!form.action) {
    ElMessage.warning('请选择处置方式')
    return
  }
  submitting.value = true
  try {
    await handleReport(props.report.id, {
      action: form.action,
      note: form.note.trim()
    })
    ElMessage.success(form.action === 'DISMISS' ? '已忽略该举报' : '处置完成')
    emit('update:visible', false)
    emit('handled', props.report)
  } catch {
    // 错误已由拦截器提示（如已处置 40901 / 非法 action 40001）
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.report-brief {
  background: #f7f8fa;
  border-radius: 6px;
  padding: 12px 14px;
  margin-bottom: 16px;
}

.brief-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 13px;
  line-height: 1.8;
}

.brief-label {
  color: #8c8c8c;
  flex-shrink: 0;
}

.brief-gap {
  margin-left: 16px;
}

.brief-value {
  color: #262626;
  word-break: break-all;
}

.action-group {
  display: flex;
  flex-direction: column;
  gap: 8px;
  align-items: stretch;
}

.action-radio {
  margin-right: 0 !important;
  height: auto;
  padding: 8px 12px;
}

.action-radio :deep(.el-radio__label) {
  line-height: 1.4;
}

.action-alert {
  margin-top: 4px;
}
</style>
