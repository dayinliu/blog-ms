package com.blog.interaction.dm.service;

import com.blog.interaction.dm.dto.DmBlockItemDTO;
import com.blog.interaction.dm.dto.DmClearConversationResultDTO;
import com.blog.interaction.dm.dto.DmConversationItemDTO;
import com.blog.interaction.dm.dto.DmCursorPage;
import com.blog.interaction.dm.dto.DmImageUploadDTO;
import com.blog.interaction.dm.dto.DmMessageDTO;
import com.blog.interaction.dm.dto.DmPermissionDTO;
import com.blog.interaction.dm.dto.DmReadRequest;
import com.blog.interaction.dm.dto.DmReadResultDTO;
import com.blog.interaction.dm.dto.DmSendMessageRequest;
import com.blog.interaction.dm.dto.DmSettingDTO;
import com.blog.interaction.dm.dto.DmSettingUpdateRequest;
import com.blog.interaction.dm.dto.DmStrangerSummaryDTO;
import com.blog.interaction.dm.dto.DmUnreadCountDTO;
import org.springframework.web.multipart.MultipartFile;

/**
 * 一对一私信核心服务契约（DM v1.0 §4/§5/§6）。
 */
public interface DmService {

    /** 受控图片读取结果（仅服务内使用，不含私有对象键）。 */
    record ImagePayload(byte[] bytes, String contentType) {
    }

    /** 权限预览（零副作用：不建会话、不写设置、不扣额度、不解锁）。 */
    DmPermissionDTO previewPermission(Long peerId);

    /** 发送消息（TEXT / IMAGE 互斥，幂等 + 频控 + 四层权限 + 私有图片原子绑定 + outbox）。 */
    DmMessageDTO sendMessage(DmSendMessageRequest request);

    /** 撤回消息（数据库同源毫秒时间 ≤120s，全响应脱敏，未读同步扣减，不重置额度/解锁）。 */
    DmMessageDTO recallMessage(Long messageId);

    /** 会话列表（box=PRIMARY|STRANGER，联合倒序游标绑定用户与分组）。 */
    DmCursorPage<DmConversationItemDTO> listConversations(String box, String cursor, int size);

    /** 陌生人折叠摘要（通用文案防骚扰预览外露）。 */
    DmStrangerSummaryDTO strangerSummary();

    /** 单侧删除会话（幂等：推进本人清除水位 + 已读 + 未读清零 + 隐藏，不动首发/解锁/对端/证据）。 */
    DmClearConversationResultDTO clearConversation(Long conversationId);

    /** 历史与断线补偿分页（beforeId/afterId 互斥，强加本人清除水位与成员校验）。 */
    DmCursorPage<DmMessageDTO> listMessages(Long conversationId, Long beforeId, Long afterId, int size);

    /** 单调推进阅读游标并按 SQL 重算未读（仅通知本人设备，不向对方发已读回执）。 */
    DmReadResultDTO markRead(Long conversationId, DmReadRequest request);

    /** 总未读与两组分项（折叠不等于已读）。 */
    DmUnreadCountDTO unreadCount();

    /** 获取当前用户接收隐私设置（缺失返回 ALL，不补写默认行）。 */
    DmSettingDTO getSettings();

    /** 更新当前用户接收隐私设置（仅本人 UPSERT，不拿会话锁）。 */
    DmSettingDTO updateSettings(DmSettingUpdateRequest request);

    /** 本人主动拉黑列表。 */
    DmCursorPage<DmBlockItemDTO> listBlocks(String cursor, int size);

    /** 幂等拉黑并同事务删除双向关注（MQ 事件 afterCommit）。 */
    void block(Long peerId);

    /** 幂等解黑（不恢复关注、不重置额度与解锁）。 */
    void unblock(Long peerId);

    /** 上传私信图片到独立私有桶并落 dm_media TEMP（30 分钟过期）。 */
    DmImageUploadDTO uploadImage(MultipartFile file, Long peerId);

    /** 读取受控私信图片字节（失败抛 {@link DmMessageImageException} 以显式输出 HTTP 状态码）。 */
    ImagePayload readMessageImage(Long messageId);
}
