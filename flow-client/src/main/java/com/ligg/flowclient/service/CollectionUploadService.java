package com.ligg.flowclient.service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.ligg.api.bangumiapi.BangumiClient;
import com.ligg.common.entity.UserBgmCollectionEntity;
import com.ligg.common.entity.UserOauthEntity;
import com.ligg.common.exception.BangumiResourceGoneException;
import com.ligg.common.exception.LoginExpiredException;
import com.ligg.common.statuenum.CollectionRemoteSyncStatus;
import com.ligg.common.thirdparty.bangumi.request.UpdateCollectionBody;
import com.ligg.common.thirdparty.bangumi.response.SubjectDetailDto;
import com.ligg.flowclient.mapper.UserBgmCollectionMapper;
import com.ligg.flowclient.module.vo.CollectionUpdateVo;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.Objects;

/** 收藏记录在第一阶段充当持久化的合并式发件箱。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CollectionUploadService {
    private final LocalCollectionWriter writer;
    private final UserBgmCollectionMapper mapper;
    private final CollectionWriteLock lock;
    private final BangumiOAuthTokenService tokens;
    private final BangumiOAuthExecutor oauthExecutor;
    private final BangumiClient client;
    private final ObjectMapper json;

    /** 远端上传连续失败上限，达到后终止重试。 */
    private static final int MAX_ATTEMPTS = 5;

    /** 必须在与本地编辑相同的条目级锁下执行。 */
    public CollectionUpdateVo upload(UserBgmCollectionEntity row) {
        return upload(row, false);
    }

    private CollectionUpdateVo upload(UserBgmCollectionEntity row, boolean recovered) {
        if (CollectionRemoteSyncStatus.PENDING != row.getRemoteSyncStatus()) return result(row);
        // 完整同步任务负责数据对账；普通保存操作在任务完成前只保留本地变更。
        if (mapper.countBlockedSyncItems(row.getUserId(), row.getSubjectId()) > 0)
            return mark(row, CollectionRemoteSyncStatus.CONFLICT);
        if (mapper.countActiveSyncTasks(row.getUserId(), row.getSubjectType()) > 0) return result(row);
        String savedPayload = row.getPendingPayload();
        String savedBaseline = row.getRemoteBaseline();
        String savedComment = row.getComment();
        try {
            var oauth = tokens.findBangumiOauth(row.getUserId());
            if (!sameBinding(row, oauth)) return mark(row, CollectionRemoteSyncStatus.AUTH_REQUIRED);
            // 上传必须携带用户绑定令牌：缺失说明授权已失效，等用户重新授权而不是按匿名请求继续。
            if (!StringUtils.hasText(oauth.getAccessToken()))
                return mark(row, CollectionRemoteSyncStatus.AUTH_REQUIRED);
            var body = writer.readPayload(row.getPendingPayload());
            var detail = oauthExecutor.execute(oauth, token -> client.getSubject(row.getSubjectId(), token));
            var current = remoteFields(detail);
            if (detail.getInterest() == null && body.getType() == null) body.setType(row.getType());
            boolean needsUpload = !matches(body, current);
            // 如果在记录远端基线前崩溃，就无法证明当前远端值是旧数据。
            if (recovered && row.getRemoteBaseline() == null && detail.getInterest() != null
                    && needsUpload) return mark(row, CollectionRemoteSyncStatus.CONFLICT);
            if (row.getRemoteBaseline() != null && needsUpload
                    && !sameEditedFields(body, writer.readPayload(row.getRemoteBaseline()), current)) {
                return mark(row, CollectionRemoteSyncStatus.CONFLICT);
            }
            row.setPendingPayload(writer.writeJson(body));
            if (row.getRemoteBaseline() == null) {
                row.setRemoteBaseline(writer.writeJson(current));
            // 在发起 HTTP 请求前提交远端基线，重试时才能检测期间发生的远端编辑。
            persist(row);
            }
            savedBaseline = row.getRemoteBaseline();
            if (!sameBinding(row, tokens.findBangumiOauth(row.getUserId())))
                return mark(row, CollectionRemoteSyncStatus.AUTH_REQUIRED);
            if (needsUpload) {
                oauthExecutor.execute(oauth, token -> {
                    client.updateCollection(token, row.getSubjectId(), body);
                    return null;
                });
                detail = oauthExecutor.execute(oauth, token -> client.getSubject(row.getSubjectId(), token));
            }
            if (!sameBinding(row, tokens.findBangumiOauth(row.getUserId())))
                return mark(row, CollectionRemoteSyncStatus.AUTH_REQUIRED);
            if (detail.getInterest() == null || !matches(body, remoteFields(detail))) {
                return mark(row, CollectionRemoteSyncStatus.CONFLICT);
            }
            if (body.getComment() != null) row.setComment(detail.getInterest().getComment());
            row.setBgmInterestId(detail.getInterest().getId());
            row.setBgmUpdatedAt(detail.getInterest().getUpdatedAt());
            row.setSyncTime(LocalDateTime.now());
            row.setPendingPayload(null);
            row.setRemoteBaseline(null);
            row.setNextRetryAt(null);
            return mark(row, CollectionRemoteSyncStatus.SYNCED);
        } catch (LoginExpiredException e) {
            return mark(row, CollectionRemoteSyncStatus.AUTH_REQUIRED);
        } catch (BangumiResourceGoneException e) {
            // 条目已被 Bangumi 删除/合并：重试永远不会成功，直接退出 PENDING 队列。
            if (row.getPendingPayload() == null) row.setPendingPayload(savedPayload);
            if (row.getRemoteBaseline() == null) row.setRemoteBaseline(savedBaseline);
            return terminate(row, CollectionSyncFailurePolicy.SUBJECT_GONE, e);
        } catch (RuntimeException e) {
            row.setComment(savedComment);
            if (row.getPendingPayload() == null) row.setPendingPayload(savedPayload);
            if (row.getRemoteBaseline() == null) row.setRemoteBaseline(savedBaseline);
            int attempt = (row.getRetryCount() == null ? 0 : row.getRetryCount()) + 1;
            if (attempt >= MAX_ATTEMPTS) {
                // 重试次数耗尽同样按终态收尾。
                return terminate(row, CollectionSyncFailurePolicy.RETRY_EXHAUSTED, e);
            }
            // 保留本地写入和上传意图，但不记录私有数据或令牌。
            log.warn("收藏上传待重试 userId={} subjectId={} attempt={} error={}",
                    row.getUserId(), row.getSubjectId(), attempt, e.getClass().getSimpleName());
            row.setRetryCount(attempt);
            row.setNextRetryAt(LocalDateTime.now().plusSeconds(Math.min(3600, 30L << Math.min(attempt, 7))));
            row.setRemoteSyncStatus(CollectionRemoteSyncStatus.PENDING);
            try { persist(row); }
            catch (RuntimeException storeError) {
                log.warn("收藏上传状态暂未回写 subjectId={}", row.getSubjectId());
            }
            return result(row);
        }
    }

    /**
     * 终止远端上传：状态退到 LOCAL_ONLY（不在 PENDING 队列内），保留本地收藏与待上传内容供用户核对。
     */
    private CollectionUpdateVo terminate(UserBgmCollectionEntity row, String reason, RuntimeException error) {
        row.setRemoteSyncStatus(CollectionRemoteSyncStatus.LOCAL_ONLY);
        row.setNextRetryAt(null);
        try {
            persist(row);
        } catch (RuntimeException storeError) {
            log.warn("收藏上传终态未回写 subjectId={}", row.getSubjectId());
        }
        log.warn("收藏上传已终止 userId={} subjectId={} reason={} error={}",
                row.getUserId(), row.getSubjectId(), reason, error.getClass().getSimpleName());
        return result(row);
    }

    public CollectionUpdateVo retry(Long userId, int subjectId) {
        return lock.execute(userId, subjectId, () -> {
            var row = writer.find(userId, subjectId);
            if (row == null) throw new IllegalArgumentException("收藏不存在");
            // 冲突和账号绑定变化需要用户重新确认；重试不能覆盖这些状态。
            if (CollectionRemoteSyncStatus.AUTH_REQUIRED == row.getRemoteSyncStatus()
                    && sameBinding(row, tokens.findBangumiOauth(userId))) {
                row.setRemoteSyncStatus(CollectionRemoteSyncStatus.PENDING);
            }
            return upload(row, true);
        });
    }

    @Scheduled(initialDelayString = "${anime-flow.collection-upload.initial-delay-ms:60000}",
            fixedDelayString = "${anime-flow.collection-upload.retry-delay-ms:60000}")
    public void retryPending() {
        for (var row : mapper.selectPendingUploads()) {
            try { retry(row.getUserId(), row.getSubjectId()); }
            catch (RuntimeException e) {
                log.debug("收藏上传留待下轮 subjectId={}", row.getSubjectId());
            }
        }
    }

    private boolean sameBinding(UserBgmCollectionEntity row, UserOauthEntity oauth) {
        return oauth != null && row.getSyncOauthId() != null
                && Objects.equals(row.getSyncOauthId(), oauth.getId())
                && Objects.equals(row.getBgmAccountUid(), oauth.getPlatformUid());
    }

    private CollectionUpdateVo mark(UserBgmCollectionEntity row, CollectionRemoteSyncStatus status) {
        row.setRemoteSyncStatus(status);
        persist(row);
        return result(row);
    }

    private void persist(UserBgmCollectionEntity row) {
        if (mapper.updateRemoteState(row) != 1) throw new IllegalStateException("收藏版本已变化");
    }

    public static CollectionUpdateVo result(UserBgmCollectionEntity row) {
        return new CollectionUpdateVo(true, row.getRemoteSyncStatus(),
                row.getVersion() == null ? 0 : row.getVersion());
    }

    private UpdateCollectionBody remoteFields(SubjectDetailDto detail) {
        if (detail == null) throw new IllegalStateException("Bangumi 条目响应为空");
        var result = new UpdateCollectionBody();
        var interest = detail.getInterest();
        if (interest != null) {
            result.setType(interest.getType());
            result.setRate(interest.getRate());
            result.setComment(interest.getComment());
            result.setTags(interest.getTags());
            result.setPrivate_(interest.getPrivately());
        }
        return result;
    }

    private boolean matches(UpdateCollectionBody expected, UpdateCollectionBody actual) {
        JsonNode expectedJson = json.valueToTree(expected), actualJson = json.valueToTree(actual);
        for (var field : expectedJson.properties()) {
            if (CollectionFieldComparison.matchesWriteResult(field.getKey(), field.getValue(), actualJson.get(field.getKey()))) return false;
        }
        return true;
    }

    private boolean sameEditedFields(UpdateCollectionBody edits, UpdateCollectionBody before, UpdateCollectionBody now) {
        JsonNode editJson = json.valueToTree(edits), beforeJson = json.valueToTree(before), nowJson = json.valueToTree(now);
        var fields = editJson.propertyNames().iterator();
        while (fields.hasNext()) {
            String name = fields.next();
            if (!CollectionFieldComparison.same(name, beforeJson.get(name), nowJson.get(name))) return false;
        }
        return true;
    }
}
