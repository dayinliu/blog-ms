<script setup>
import { ref, computed } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useRouter } from 'vue-router'
import { deleteComment } from '@/api/comment'
import { formatDateTime } from '@/utils/format'
import { useAuthStore } from '@/stores/auth'
import ReportDialog from '@/components/ReportDialog.vue'

/**
 * 评论节点（递归树）：昵称/头像点击直达主页、@回复提示、本人可删、他人可举报。
 * 回复逻辑由父组件统一管理（同一输入框），仅 emit('reply', node)。
 */
const props = defineProps({
  comment: { type: Object, required: true },
  /** 当前正要回复的节点 id（高亮按钮） */
  activeReplyId: { type: Number, default: null }
})

const emit = defineEmits(['reply', 'deleted'])

const router = useRouter()
const auth = useAuthStore()
const expanded = ref(true)
const reportVisible = ref(false)

const children = computed(() => props.comment.children || [])

const displayName = computed(
  () => props.comment.nickname || props.comment.username || '匿名用户'
)

/** 本人或 ADMIN 可删除 */
const canDelete = computed(() => {
  if (!auth.isLoggedIn) return false
  if (auth.isAdmin) return true
  return auth.user?.id != null && Number(auth.user.id) === Number(props.comment.userId)
})

/** 他人评论可举报（本人评论无需举报） */
const canReport = computed(
  () => auth.isLoggedIn && !canDelete.value
)

function goAuthor() {
  if (props.comment.userId) router.push(`/user/${props.comment.userId}`)
}

function onReply() {
  emit('reply', props.comment)
}

async function onDelete() {
  try {
    await ElMessageBox.confirm('确定删除这条评论吗？', '删除评论', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }
  try {
    await deleteComment(props.comment.id)
    ElMessage.success('评论已删除')
    emit('deleted', props.comment)
  } catch {
    /* 拦截器已提示 */
  }
}

/** 子节点冒泡：原样上抛事件，避免误用父级 props.comment */
function onChildReply(comment) {
  emit('reply', comment)
}

function onChildDeleted(comment) {
  emit('deleted', comment)
}

function toggle() {
  expanded.value = !expanded.value
}
</script>

<template>
  <div class="comment-item">
    <el-avatar
      :size="38"
      class="comment-avatar"
      :src="comment.avatarUrl || undefined"
      @click="goAuthor"
    >
      {{ displayName.slice(0, 1).toUpperCase() }}
    </el-avatar>
    <div class="comment-main">
      <div class="comment-header">
        <span class="comment-username" @click="goAuthor">{{ displayName }}</span>
        <span v-if="comment.replyToNickname" class="comment-reply-tag">
          回复 @{{ comment.replyToNickname }}
        </span>
        <span class="comment-time">{{ formatDateTime(comment.createdAt) }}</span>
      </div>
      <div class="comment-content">{{ comment.content }}</div>
      <div class="comment-actions">
        <el-button
          link
          type="primary"
          size="small"
          :class="{ 'is-active': activeReplyId === comment.id }"
          @click="onReply"
        >回复</el-button>
        <el-button v-if="canDelete" link type="danger" size="small" @click="onDelete">删除</el-button>
        <el-button
          v-if="canReport"
          link
          type="warning"
          size="small"
          @click="reportVisible = true"
        >举报</el-button>
        <el-button
          v-if="children.length"
          link
          size="small"
          type="info"
          @click="toggle"
        >{{ expanded ? '收起回复' : `展开 ${children.length} 条回复` }}</el-button>
      </div>

      <div v-if="children.length && expanded" class="comment-children">
        <CommentItem
          v-for="child in children"
          :key="child.id"
          :comment="child"
          :active-reply-id="activeReplyId"
          @reply="onChildReply"
          @deleted="onChildDeleted"
        />
      </div>
    </div>

    <ReportDialog
      v-if="canReport"
      v-model="reportVisible"
      target-type="COMMENT"
      :target-id="comment.id"
      :target-label="comment.content"
    />
  </div>
</template>

<style scoped>
.is-active {
  font-weight: 700;
}
</style>
