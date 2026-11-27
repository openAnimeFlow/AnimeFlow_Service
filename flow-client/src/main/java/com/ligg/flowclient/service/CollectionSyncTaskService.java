package com.ligg.flowclient.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ligg.common.entity.UserOauthEntity;
import com.ligg.common.exception.BangumiAuthorizationException;
import com.ligg.common.statuenum.BgmCollectionSyncStatus;
import com.ligg.common.statuenum.CollectionSyncItemStatus;
import com.ligg.common.statuenum.CollectionSyncOperation;
import com.ligg.common.statuenum.CollectionSyncTaskErrorCode;
import com.ligg.flowclient.mapper.CollectionSyncConflictMapper;
import com.ligg.flowclient.mapper.CollectionSyncTaskMapper;
import com.ligg.common.entity.CollectionSyncConflictEntity;
import com.ligg.common.entity.CollectionSyncTaskEntity;
import com.ligg.flowclient.module.vo.CollectionConflictVo;
import com.ligg.flowclient.module.vo.UserBgmCollectionSyncStatusVo;
import com.ligg.common.statuenum.CollectionSyncPhase;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class CollectionSyncTaskService {
    private static final long COOLDOWN_SECONDS = 60 * 60;

    private final CollectionSyncTaskMapper tasks;
    private final CollectionSyncConflictMapper items;
    private final CollectionWriteLock locks;
    private final BangumiOAuthTokenService tokens;
    private final CollectionSyncEvents events;

    public void changed(Long userId) { events.changed(userId); }

    // 使用保留的负数条目 ID 串行化任务注册；持有该锁时不执行 HTTP 请求。
    public CollectionSyncTaskEntity createOrGet(Long userId, int subjectType, String requestId) {
        if (!Set.of(1,2,3,4,6).contains(subjectType)) throw new IllegalArgumentException("条目大类无效");
        if (requestId == null || requestId.isBlank() || requestId.length() > 80)
            throw new IllegalArgumentException("requestId 无效");
        return locks.execute(userId, -2, () -> {
            UserOauthEntity oauth = tokens.requireBangumiOauth(userId);
            var previous = tasks.selectRequest(userId, requestId);
            if (previous != null) return previous;
            var active = tasks.selectActive(userId);
            if (active != null && sameBinding(active, oauth)) return active;
            if (active != null) cancel(active);
            var latest = tasks.selectLatest(userId);
            if (isWithinCooldown(latest)) return latest;
            var task = new CollectionSyncTaskEntity();
            task.setUserId(userId); task.setSubjectType(subjectType);
            task.setRequestId(requestId); task.setOauthId(oauth.getId());
            task.setBgmAccountUid(oauth.getPlatformUid());
            task.setStatus(BgmCollectionSyncStatus.QUEUED); task.setPhase(CollectionSyncPhase.SCANNING);
            task.setCreatedAt(LocalDateTime.now()); task.setStatusVersion(0L);
            task.setTotalCount(0); task.setImportedCount(0); task.setUploadedCount(0);
            task.setUnchangedCount(0); task.setConflictCount(0); task.setResolvedCount(0); task.setFailedCount(0);
            // 异步分发前先通过自动提交完成任务持久化。
            tasks.insert(task);
            changed(userId);
            return task;
        });
    }

    public boolean sameBinding(CollectionSyncTaskEntity task, UserOauthEntity oauth) {
        return oauth != null && Objects.equals(task.getOauthId(), oauth.getId())
                && Objects.equals(task.getBgmAccountUid(), oauth.getPlatformUid());
    }

    /** 成功同步后的一小时用户级冷却。 */
    public boolean isWithinCooldown(CollectionSyncTaskEntity task) {
        return task != null && BgmCollectionSyncStatus.SUCCESS == task.getStatus() && task.getFinishedAt() != null
                && LocalDateTime.now().isBefore(task.getFinishedAt().plusSeconds(COOLDOWN_SECONDS));
    }

    /**
     * 同步任务执行前的绑定校验。
     * <p>
     * 收藏同步的上游调用必须携带用户绑定的令牌：匿名响应虽然返回 200，但不含 interest，
     * 会让“未授权”被当成“远端没有收藏”，进而覆盖远端数据。该校验属于同步策略，
     * 因此放在这里而不是通用 Client 或 OAuth 执行器里。
     */
    public UserOauthEntity requireBinding(CollectionSyncTaskEntity task) {
        if (BgmCollectionSyncStatus.CANCELLED == task.getStatus()) {
            throw new IllegalArgumentException(CollectionSyncTaskErrorCode.SYNC_BINDING_CHANGED.toString());
        }
        var oauth = tokens.findBangumiOauth(task.getUserId());
        if (!sameBinding(task, oauth)) {
            cancel(task);
            throw new IllegalArgumentException(CollectionSyncTaskErrorCode.SYNC_BINDING_CHANGED.toString());
        }
        if (!StringUtils.hasText(oauth.getAccessToken())) {
            // 令牌丢失属于需要重新授权的绑定问题：不取消任务，交由重试预算与终态收尾。
            throw new BangumiAuthorizationException();
        }
        return oauth;
    }

    public void cancel(CollectionSyncTaskEntity task) {
        tasks.updateWithStatusVersion(new LambdaUpdateWrapper<CollectionSyncTaskEntity>()
                .eq(CollectionSyncTaskEntity::getId,  task.getId())
                .set(CollectionSyncTaskEntity::getStatus,  BgmCollectionSyncStatus.CANCELLED)
                .set(CollectionSyncTaskEntity::getErrorCode,  CollectionSyncTaskErrorCode.SYNC_BINDING_CHANGED)
                .set(CollectionSyncTaskEntity::getFinishedAt,  LocalDateTime.now()));
        task.setStatus(BgmCollectionSyncStatus.CANCELLED);
        task.setStatusVersion(task.getStatusVersion() == null ? 1L : task.getStatusVersion() + 1);
        task.setErrorCode(CollectionSyncTaskErrorCode.SYNC_BINDING_CHANGED);
        changed(task.getUserId());
    }

    public CollectionSyncTaskEntity owned(Long userId, Long taskId) {
        var task = tasks.selectOwned(userId, taskId);
        if (task == null) throw new IllegalArgumentException("同步任务不存在");
        return task;
    }

    public List<CollectionConflictVo> conflicts(Long userId, Long taskId, int offset, int limit) {
        var task = owned(userId, taskId);
        if (task.getStatus().isTerminal()) return List.of();
        requireBinding(task);
        return items.selectConflicts(userId, taskId, Math.min(Math.max(limit,1),100), Math.max(offset,0))
                .stream().map(item -> {
                    var vo = new CollectionConflictVo();
                    vo.setConflictId(item.getId()); vo.setSubjectId(item.getSubjectId());
                    vo.setSubjectType(item.getSubjectType()); vo.setSubjectName(item.getSubjectName());
                    vo.setSubjectImage(item.getSubjectImage()); vo.setLocalType(item.getLocalType());
                    vo.setRemoteType(item.getRemoteType()); vo.setLocalVersion(item.getLocalVersion());
                    vo.setConflictVersion(item.getConflictVersion());
                    vo.setStatus(item.getStatus() == null ? null : item.getStatus().name());
                    return vo;
                }).toList();
    }

    /**
     * 用户取消（逻辑删除）本地收藏后，终结该条目未完成的同步明细。
     * 否则已删除的条目会以旧冲突的形式重新出现，并在提交决议时把本地行重新改回
     * CONFLICT，进而阻塞后续重新收藏的上传。调用方应持有该条目的写锁。
     */
    public void dismissItemsForCancelledSubject(Long userId, int subjectId) {
        var openStatuses = List.of(CollectionSyncItemStatus.CONFLICT,
                CollectionSyncItemStatus.RESOLUTION_PENDING,
                CollectionSyncItemStatus.APPLY_PENDING,
                CollectionSyncItemStatus.FAILED);
        var pending = items.selectList(new LambdaQueryWrapper<CollectionSyncConflictEntity>()
                .eq(CollectionSyncConflictEntity::getUserId, userId)
                .eq(CollectionSyncConflictEntity::getSubjectId, subjectId)
                .in(CollectionSyncConflictEntity::getStatus, openStatuses));
        if (pending.isEmpty()) return;
        var affectedTaskIds = pending.stream()
                .map(CollectionSyncConflictEntity::getTaskId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        for (var item : pending) {
            // 以 UNCHANGED 收尾：既不上传也不导入，只终结这条明细。
            items.update(null, new LambdaUpdateWrapper<CollectionSyncConflictEntity>()
                    .eq(CollectionSyncConflictEntity::getId, item.getId())
                    .in(CollectionSyncConflictEntity::getStatus, openStatuses)
                    .set(CollectionSyncConflictEntity::getStatus, CollectionSyncItemStatus.DONE)
                    .set(CollectionSyncConflictEntity::getOperation, CollectionSyncOperation.UNCHANGED)
                    .set(CollectionSyncConflictEntity::getSelectedType, null)
                    .set(CollectionSyncConflictEntity::getDesiredPayload, null)
                    .set(CollectionSyncConflictEntity::getErrorCode, null)
                    .set(CollectionSyncConflictEntity::getResolvedAt, LocalDateTime.now()));
        }
        for (Long taskId : affectedTaskIds) {
            var task = tasks.selectById(taskId);
            if (task == null || task.getStatus().isTerminal()) {
                continue;
            }
            if (!sameBinding(task, tokens.findBangumiOauth(task.getUserId()))) {
                // 绑定已变化时按既有规则取消任务；删除收藏本身不应因此失败。
                cancel(task);
                continue;
            }
            summarize(task);
        }
    }

    public void summarize(CollectionSyncTaskEntity task) {
        summarize(task, false);
    }

    void finishPass(CollectionSyncTaskEntity task) {
        summarize(task, true);
    }

    private void summarize(CollectionSyncTaskEntity task, boolean passCompleted) {
        requireBinding(task);
        int total = 0, conflicts = 0, failed = 0, retryableFailed = 0;
        int pending = 0, imported = 0, uploaded = 0, unchanged = 0, resolved = 0;
        for (var group : items.countByResult(task.getId())) {
            int count = group.itemCount();
            total += count;
            switch (group.status()) {
                case CONFLICT -> conflicts += count;
                case FAILED -> {
                    failed += count;
                    if (!CollectionSyncFailurePolicy.isPermanentErrorCode(group.errorCode())) retryableFailed += count;
                }
                case DONE -> {
                    switch (group.operation()) {
                        case IMPORT -> imported += count;
                        case UPLOAD -> uploaded += count;
                        case RESOLVE -> resolved += count;
                        case UNCHANGED -> unchanged += count;
                        case null -> unchanged += count;
                    }
                }
                default -> pending += count;
            }
        }
        BgmCollectionSyncStatus status = pending > 0 ? BgmCollectionSyncStatus.RUNNING
                : conflicts > 0 ? BgmCollectionSyncStatus.WAITING_CONFLICT
                : retryableFailed > 0 ? BgmCollectionSyncStatus.PARTIAL_FAILED
                : failed > 0 ? BgmCollectionSyncStatus.FAILED
                : BgmCollectionSyncStatus.SUCCESS;
        boolean terminal = status.isTerminal();
        tasks.updateWithStatusVersion(new LambdaUpdateWrapper<CollectionSyncTaskEntity>()
                .eq(CollectionSyncTaskEntity::getId, task.getId())
                .notIn(CollectionSyncTaskEntity::getStatus, BgmCollectionSyncStatus.CANCELLED,
                        BgmCollectionSyncStatus.SUCCESS, BgmCollectionSyncStatus.FAILED)
                .set(CollectionSyncTaskEntity::getStatus, status)
                .set(passCompleted || terminal, CollectionSyncTaskEntity::getErrorCode, null)
                .set(CollectionSyncTaskEntity::getTotalCount, total)
                .set(CollectionSyncTaskEntity::getImportedCount, imported)
                .set(CollectionSyncTaskEntity::getUploadedCount, uploaded)
                .set(CollectionSyncTaskEntity::getUnchangedCount, unchanged)
                .set(CollectionSyncTaskEntity::getConflictCount, conflicts)
                .set(CollectionSyncTaskEntity::getResolvedCount, resolved)
                .set(CollectionSyncTaskEntity::getFailedCount, failed)
                .set(CollectionSyncTaskEntity::getHeartbeatAt, LocalDateTime.now())
                .set(CollectionSyncTaskEntity::getFinishedAt, terminal ? LocalDateTime.now() : null));
        changed(task.getUserId());
    }

    public UserBgmCollectionSyncStatusVo status(Long userId) {
        var task = tasks.selectActive(userId);
        if (task != null && !sameBinding(task,tokens.findBangumiOauth(userId))) cancel(task);
        if (task == null) task = tasks.selectLatest(userId);
        if (task != null) return toStatus(task);
        var vo = new UserBgmCollectionSyncStatusVo();
        vo.setUserId(userId); vo.setStatus(BgmCollectionSyncStatus.IDLE);
        vo.setSyncedCount(0); vo.setTotalCount(0);
        return vo;
    }

    /**
     * 为旧版客户端生成兼容状态快照。
     * 旧版客户端只识别 IDLE、RUNNING、SUCCESS、FAILED，并通过 GET /sync 轮询；
     * SSE 接口继续返回完整的任务状态机。
     */
    public UserBgmCollectionSyncStatusVo legacyStatus(Long userId) {
        UserBgmCollectionSyncStatusVo vo = status(userId);
        if (vo.getStatus() == null) return vo;
        switch (vo.getStatus()) {
            case QUEUED, RUNNING -> vo.setStatus(BgmCollectionSyncStatus.RUNNING);
            case WAITING_CONFLICT, PARTIAL_FAILED, CANCELLED -> vo.setStatus(BgmCollectionSyncStatus.FAILED);
            default -> { }
        }
        return vo;
    }

    public UserBgmCollectionSyncStatusVo toStatus(CollectionSyncTaskEntity task) {
        var vo = new UserBgmCollectionSyncStatusVo();
        vo.setTaskId(task.getId()); vo.setUserId(task.getUserId());
        vo.setStatus(task.getStatus());
        vo.setPhase(task.getPhase() == null ? null : task.getPhase().name());
        vo.setTotalCount(task.getTotalCount()); vo.setImportedCount(task.getImportedCount());
        vo.setUploadedCount(task.getUploadedCount()); vo.setUnchangedCount(task.getUnchangedCount());
        vo.setPendingConflictCount(task.getStatus().isTerminal() ? 0 : zero(task.getConflictCount()));
        vo.setFailedCount(task.getFailedCount());
        vo.setStatusVersion(task.getStatusVersion());
        vo.setSyncedCount(zero(task.getImportedCount())+zero(task.getUploadedCount())
                +zero(task.getUnchangedCount())+zero(task.getResolvedCount()));
        if (CollectionSyncPhase.SCANNING == task.getPhase()) {
            // 扫描五个远端列表时，继续展示重构前的进度信息。
            vo.setScannedCount(items.selectCount(new LambdaQueryWrapper<CollectionSyncConflictEntity>()
                    .eq(CollectionSyncConflictEntity::getTaskId, task.getId())).intValue());
        } else {
            vo.setScannedCount(0);
        }
        vo.setMessage(task.getErrorCode() == null ? null : task.getErrorCode().name());
        if (task.getStartedAt()!=null) vo.setStartedAt(task.getStartedAt().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli());
        if (task.getFinishedAt()!=null) vo.setFinishedAt(task.getFinishedAt().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli());
        return vo;
    }
    private int zero(Integer n) { return n == null ? 0 : n; }
}
