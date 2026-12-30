package com.blog.interaction.dm.job;

import com.blog.common.core.Result;
import com.blog.contract.feign.MediaPrivateClient;
import com.blog.interaction.dm.entity.DmMedia;
import com.blog.interaction.dm.mapper.DmMediaMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * 过期临时私信媒体清理任务（DM v1.0 §6.5）：
 * 1. 扫描 {@code status='TEMP' AND expires_at <= CURRENT_TIMESTAMP(3)}；
 * 2. 短事务内 {@code lockIfExpiredTemp} 核实仍处于过期 TEMP；
 * 3. 锁外调用 media-service 内部幂等 DELETE；
 * 4. 删除成功后以相同 TEMP + 过期条件删除元数据行；失败保留行供重试，绝不触碰 BOUND 对象。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DmMediaCleanupJob {

    static final int BATCH_SIZE = 50;

    private final DmMediaMapper mediaMapper;
    private final MediaPrivateClient mediaPrivateClient;
    private final PlatformTransactionManager transactionManager;

    @Scheduled(fixedDelayString = "${dm.media.cleanup-interval-ms:60000}")
    public void cleanupExpiredTemp() {
        List<DmMedia> expired = mediaMapper.selectExpiredTemp(BATCH_SIZE);
        if (expired == null || expired.isEmpty()) {
            return;
        }
        for (DmMedia candidate : expired) {
            cleanupSingle(candidate.getId());
        }
    }

    /** 清理单条过期 TEMP 媒体（返回是否完成删除）。 */
    public boolean cleanupSingle(Long mediaId) {
        if (mediaId == null) {
            return false;
        }
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        String objectKey = tx.execute(status -> {
            DmMedia locked = mediaMapper.lockIfExpiredTemp(mediaId);
            if (locked == null || !"TEMP".equals(locked.getStatus())) {
                return null;
            }
            return locked.getObjectKey();
        });
        if (objectKey == null) {
            return false;
        }
        // 锁外调用私有存储幂等删除，严格校验 Result.code == Result.OK
        try {
            Result<Void> resp = mediaPrivateClient.delete(objectKey);
            if (resp == null || resp.getCode() != Result.OK) {
                log.warn("DM 过期 TEMP 对象删除返回失败，保留元数据待重试 mediaId={} objectKey={} code={}",
                        mediaId, objectKey, resp == null ? "null" : resp.getCode());
                return false;
            }
        } catch (Exception e) {
            log.warn("DM 过期 TEMP 对象删除失败，保留元数据待重试 mediaId={} objectKey={}: {}",
                    mediaId, objectKey, e.getMessage());
            return false;
        }
        int deleted = mediaMapper.deleteIfStillExpiredTemp(mediaId);
        return deleted == 1;
    }
}
