package com.ligg.flowclient.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.ligg.api.bangumiapi.BangumiClient;
import com.ligg.common.entity.UserBgmCollectionEntity;
import com.ligg.flowclient.mapper.CollectionSyncTaskMapper;
import com.ligg.flowclient.mapper.CollectionSyncConflictMapper;
import com.ligg.flowclient.mapper.UserBgmCollectionMapper;
import com.ligg.common.entity.CollectionSyncTaskEntity;
import com.ligg.common.entity.CollectionSyncConflictEntity;
import com.ligg.common.exception.BangumiResourceGoneException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.ligg.common.statuenum.BgmCollectionSyncStatus;
import com.ligg.common.statuenum.CollectionSyncPhase;
import com.ligg.common.statuenum.CollectionSyncItemStatus;
import com.ligg.common.statuenum.CollectionSyncTaskErrorCode;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserBgmCollectionSyncRunner {
    private static final int PAGE_SIZE = 50;

    private final CollectionSyncTaskMapper taskMapper;
    private final CollectionSyncConflictMapper items;
    private final UserBgmCollectionMapper collections;
    private final CollectionSyncTaskService tasks;
    private final CollectionSyncItemExecutor executor;
    private final CollectionWriteLock locks;
    private final BangumiOAuthExecutor oauth;
    private final BangumiClient client;

    /** 明细连续失败上限；达到后转为终态，避免无限重放。 */
    private static final int MAX_ATTEMPTS = 5;

    /** 指数退避基数（毫秒）：60s、120s、240s…。 */
    private static final long RETRY_BASE_DELAY_MS = 60_000L;

    /** 退避上限（毫秒）。 */
    private static final long RETRY_MAX_DELAY_MS = 3_600_000L;

    @Async("bgmCollectionSyncExecutor")
    public void runTask(Long taskId) {
        run(taskMapper.selectById(taskId));
    }

    @Scheduled(initialDelayString = "${anime-flow.collection-sync.initial-delay-ms:60000}",
            fixedDelayString = "${anime-flow.collection-sync.retry-delay-ms:60000}")
    public void recover() {
        var now = LocalDateTime.now();
        for (var task : taskMapper.selectRecoverable(now, now.minusSeconds(backoffSeconds(1)))) run(task);
    }

    private void run(CollectionSyncTaskEntity candidate) {
        if (candidate == null) return;
        Long taskId = candidate.getId();
        try {
            // Connection-owned lock: process death releases it, and another instance can recover immediately.
            locks.execute(candidate.getUserId(), -1, () -> {
                var task = taskMapper.selectById(taskId);
                if (task == null || task.getStatus().isTerminal()) return null;
                if (task.getErrorCode() == CollectionSyncTaskErrorCode.SYNC_RETRY_REQUIRED
                        && task.getStatus() == BgmCollectionSyncStatus.PARTIAL_FAILED
                        && task.getHeartbeatAt() != null
                        && task.getHeartbeatAt().plusSeconds(backoffSeconds(1)).isAfter(LocalDateTime.now())) return null;
                try {
                    tasks.requireBinding(task);
                    if (CollectionSyncPhase.SCANNING == task.getPhase()) scan(task);
                    long lastProgress = System.nanoTime();
                    for (var item : items.selectRunnable(taskId, LocalDateTime.now())) {
                        try {
                            executor.execute(task, item);
                        } catch (Exception e) {
                            tasks.requireBinding(task);
                            recordItemFailure(taskId, task, item, e);
                        }
                        if (System.nanoTime() - lastProgress >= 1_000_000_000L) {
                            tasks.summarize(task);
                            lastProgress = System.nanoTime();
                        }
                    }
                    tasks.finishPass(task);
                } catch (Exception e) {
                    recordTaskFailure(task, e);
                }
                return null;
            });
        } catch (IllegalStateException busy) {
            // Another instance owns this task. Its connection lock must not be released by us.
            log.debug("收藏任务由其他执行器持有 taskId={}", taskId);
        }
    }

    private void recordTaskFailure(CollectionSyncTaskEntity task, Exception error) {
        // 任务级重试标记保留到当前阶段完成；逐条失败仍使用独立的明细重试计数。
        boolean exhausted = task.getErrorCode() == CollectionSyncTaskErrorCode.SYNC_RETRY_REQUIRED;
        var now = LocalDateTime.now();
        int updated = taskMapper.updateWithStatusVersion(new LambdaUpdateWrapper<CollectionSyncTaskEntity>()
                .eq(CollectionSyncTaskEntity::getId, task.getId())
                .notIn(CollectionSyncTaskEntity::getStatus, BgmCollectionSyncStatus.CANCELLED,
                        BgmCollectionSyncStatus.SUCCESS, BgmCollectionSyncStatus.FAILED)
                .set(CollectionSyncTaskEntity::getStatus, exhausted ? BgmCollectionSyncStatus.FAILED
                        : BgmCollectionSyncStatus.PARTIAL_FAILED)
                .set(CollectionSyncTaskEntity::getErrorCode, exhausted ? null : CollectionSyncTaskErrorCode.SYNC_RETRY_REQUIRED)
                .set(CollectionSyncTaskEntity::getFinishedAt, exhausted ? now : null)
                .set(CollectionSyncTaskEntity::getHeartbeatAt, now));
        if (updated == 0) return;
        tasks.changed(task.getUserId());
        log.warn("收藏同步任务失败 taskId={} phase={} retryExhausted={} error={}",
                task.getId(), task.getPhase(), exhausted, error.getClass().getSimpleName());
    }

    /**
     * 记录一次明细失败：终态失败（上游 404/410、重试耗尽）直接收尾，其余进入指数退避。
     * 终态判定必须落库，否则 {@code selectRecoverable()} 会把这个任务永久当成待恢复任务。
     */
    private void recordItemFailure(Long taskId, CollectionSyncTaskEntity task,
                                   CollectionSyncConflictEntity item, Exception error) {
        boolean gone = BangumiResourceGoneException.isGone(error);
        int attempt = (item.getRetryCount() == null ? 0 : item.getRetryCount()) + 1;
        boolean exhausted = attempt >= MAX_ATTEMPTS;
        boolean terminal = gone || exhausted;
        String errorCode = gone ? CollectionSyncFailurePolicy.SUBJECT_GONE
                : exhausted ? CollectionSyncFailurePolicy.RETRY_EXHAUSTED
                : CollectionSyncFailurePolicy.RETRY_REQUIRED;
        LocalDateTime nextRetryAt = terminal ? null : LocalDateTime.now().plusSeconds(backoffSeconds(attempt));
        items.update(null, new LambdaUpdateWrapper<CollectionSyncConflictEntity>()
                .eq(CollectionSyncConflictEntity::getId, item.getId())
                .notIn(CollectionSyncConflictEntity::getStatus,
                        CollectionSyncItemStatus.DONE, CollectionSyncItemStatus.CONFLICT)
                .set(CollectionSyncConflictEntity::getStatus, CollectionSyncItemStatus.FAILED)
                .set(CollectionSyncConflictEntity::getErrorCode, errorCode)
                .set(CollectionSyncConflictEntity::getRetryCount, attempt)
                .set(CollectionSyncConflictEntity::getNextRetryAt, nextRetryAt));
        if (terminal) {
            log.warn("收藏同步明细终止 taskId={} itemId={} subjectId={} reason={} attempt={} error={}",
                    taskId, item.getId(), item.getSubjectId(), errorCode, attempt, error.getClass().getSimpleName());
        } else {
            log.warn("收藏同步明细待重试 taskId={} itemId={} subjectId={} attempt={} nextRetryAt={} error={}",
                    taskId, item.getId(), item.getSubjectId(), attempt, nextRetryAt,
                    error.getClass().getSimpleName());
        }
        tasks.changed(task.getUserId());
    }

    /** 指数退避：60s、120s、240s… 封顶 {@link #RETRY_MAX_DELAY_MS}。 */
    private long backoffSeconds(int attempt) {
        int shift = Math.min(Math.max(attempt - 1, 0), 10);
        long delay = RETRY_BASE_DELAY_MS << shift;
        return Math.min(Math.max(delay, 1_000L), RETRY_MAX_DELAY_MS) / 1_000L;
    }

    private void scan(CollectionSyncTaskEntity task) {
        taskMapper.updateWithStatusVersion(new LambdaUpdateWrapper<CollectionSyncTaskEntity>()
                .eq(CollectionSyncTaskEntity::getId, task.getId())
                .ne(CollectionSyncTaskEntity::getStatus, BgmCollectionSyncStatus.CANCELLED)
                .set(CollectionSyncTaskEntity::getStatus, BgmCollectionSyncStatus.RUNNING)
                .set(CollectionSyncTaskEntity::getStartedAt, LocalDateTime.now()));
        // 重扫从第一页开始，清除上次未应用的计划，避免旧快照混入本轮同步。
        items.delete(new LambdaQueryWrapper<CollectionSyncConflictEntity>()
                .eq(CollectionSyncConflictEntity::getTaskId, task.getId())
                .eq(CollectionSyncConflictEntity::getStatus, CollectionSyncItemStatus.PLANNED));
        tasks.changed(task.getUserId());
        // 已取消（逻辑删除）的收藏不参与双向同步：既不导入远端，也不作为本地上传。
        var localRows = collections.selectList(new LambdaQueryWrapper<UserBgmCollectionEntity>()
                .select(UserBgmCollectionEntity::getSubjectId, UserBgmCollectionEntity::getType)
                .eq(UserBgmCollectionEntity::getUserId, task.getUserId())
                .eq(UserBgmCollectionEntity::getSubjectType, task.getSubjectType()));
        var excluded = new HashSet<Integer>();
        var plannedSubjects = new HashSet<Integer>();
        var batch = new ArrayList<CollectionSyncConflictEntity>(PAGE_SIZE);
        for (var row : localRows) {
            if (Integer.valueOf(UserBgmCollectionEntity.TYPE_CANCELLED).equals(row.getType())) {
                excluded.add(row.getSubjectId());
            }
        }
        // No formal collection changes until all five categories have been read successfully.
        for (int type = 1; type <= 5; type++) {
            int offset = 0;
            var seen = new HashSet<Integer>();
            while (true) {
                var binding = tasks.requireBinding(task);
                int pageOffset = offset, collectionType = type;
                var page = oauth.execute(binding, token -> client.getMeCollections(token, task.getSubjectType(), collectionType, PAGE_SIZE, pageOffset));
                tasks.requireBinding(task);
                if (page == null || page.getData() == null) throw new IllegalStateException("收藏分页响应无效");
                if (page.getData().isEmpty()) {
                    if (page.getTotal() != null && offset < page.getTotal())
                        throw new IllegalStateException("收藏分页不完整");
                    break;
                }
                int added = 0;
                for (var remote : page.getData()) {
                    if (remote == null || remote.getId() == null || remote.getType() == null)
                        throw new IllegalStateException("收藏分页条目无效");
                    if (seen.add(remote.getId())) added++;
                    if (!task.getSubjectType().equals(remote.getType())) {
                        if (excluded.add(remote.getId())) {
                            log.warn("收藏扫描跳过大类不符条目 taskId={} subjectId={} expectedType={} actualType={}",
                                    task.getId(), remote.getId(), task.getSubjectType(), remote.getType());
                        }
                        if (plannedSubjects.remove(remote.getId())) {
                            batch.removeIf(item -> remote.getId().equals(item.getSubjectId()));
                            items.delete(new LambdaQueryWrapper<CollectionSyncConflictEntity>()
                                    .eq(CollectionSyncConflictEntity::getTaskId, task.getId())
                                    .eq(CollectionSyncConflictEntity::getSubjectId, remote.getId())
                                    .eq(CollectionSyncConflictEntity::getStatus, CollectionSyncItemStatus.PLANNED));
                        }
                        continue;
                    }
                    if (remote.getInterest() != null && (remote.getInterest().getType() == null
                            || remote.getInterest().getType() < 1 || remote.getInterest().getType() > 5))
                        throw new IllegalStateException("收藏分页条目无效");
                    if (excluded.contains(remote.getId())) continue;
                    var plan = new CollectionSyncConflictEntity();
                    plan.setSubjectId(remote.getId());
                    plan.setSubjectName(remote.getNameCN() == null ? remote.getName() : remote.getNameCN());
                    plan.setSubjectImage(remote.getImages() == null ? null : remote.getImages().getLarge());
                    plan.setScanSnapshot(executor.scanSnapshot(remote));
                    batch.add(plan);
                    plannedSubjects.add(remote.getId());
                }
                if (added == 0) throw new IllegalStateException("收藏分页未前进");
                writePlan(task, batch);
                offset += page.getData().size();
                heartbeat(task);
                // Preserve the pre-refactor visible progress boundary for SSE clients.
                tasks.changed(task.getUserId());
                if (page.getTotal() != null && offset >= page.getTotal()) break;
                if (page.getTotal() == null && page.getData().size() < PAGE_SIZE) break;
            }
        }
        // 排除已取消和大类不符的条目；同步不会删除本地收藏。
        for (var row : localRows) {
            if (excluded.contains(row.getSubjectId()) || !plannedSubjects.add(row.getSubjectId())) continue;
            var plan = new CollectionSyncConflictEntity();
            plan.setSubjectId(row.getSubjectId());
            batch.add(plan);
            if (batch.size() == PAGE_SIZE) writePlan(task, batch);
        }
        writePlan(task, batch);
        tasks.requireBinding(task);
        taskMapper.updateWithStatusVersion(new LambdaUpdateWrapper<CollectionSyncTaskEntity>()
                .eq(CollectionSyncTaskEntity::getId, task.getId())
                .ne(CollectionSyncTaskEntity::getStatus, BgmCollectionSyncStatus.CANCELLED)
                .set(CollectionSyncTaskEntity::getPhase, CollectionSyncPhase.APPLYING)
                .set(CollectionSyncTaskEntity::getErrorCode, null));
        task.setPhase(CollectionSyncPhase.APPLYING);
        task.setErrorCode(null);
        tasks.changed(task.getUserId());
    }

    private void writePlan(CollectionSyncTaskEntity task, List<CollectionSyncConflictEntity> batch) {
        if (batch.isEmpty()) return;
        items.upsertPlan(task, batch);
        batch.clear();
    }

    private void heartbeat(CollectionSyncTaskEntity task) {
        taskMapper.updateWithStatusVersion(new LambdaUpdateWrapper<CollectionSyncTaskEntity>()
                .eq(CollectionSyncTaskEntity::getId, task.getId())
                .ne(CollectionSyncTaskEntity::getStatus, BgmCollectionSyncStatus.CANCELLED)
                .set(CollectionSyncTaskEntity::getHeartbeatAt, LocalDateTime.now()));
    }
}
