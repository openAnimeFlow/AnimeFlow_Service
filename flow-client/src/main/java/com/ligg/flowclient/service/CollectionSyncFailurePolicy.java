package com.ligg.flowclient.service;

import com.ligg.common.entity.CollectionSyncConflictEntity;
import com.ligg.common.statuenum.CollectionSyncItemStatus;

/**
 * 收藏同步明细的失败分类。
 * <p>
 * 明细表没有独立的终态枚举值，终态由 {@code status=FAILED} 加终态错误码表达，
 */
public final class CollectionSyncFailurePolicy {

    /** 条目在上游已被删除或合并，重试永远不会成功。 */
    public static final String SUBJECT_GONE = "SUBJECT_GONE";

    /** 可重试失败，等待下一次调度。 */
    public static final String RETRY_REQUIRED = "ITEM_RETRY_REQUIRED";

    /** 可重试失败次数耗尽，转为终态。 */
    public static final String RETRY_EXHAUSTED = "ITEM_RETRY_EXHAUSTED";

    /** 旧版已落库的评论失败明细仍按终态处理。 */
    public static final String UNSUPPORTED_COMMENT = "BANGUMI_COMMENT_UNSUPPORTED";

    private CollectionSyncFailurePolicy() {
    }

    public static boolean isPermanentErrorCode(String errorCode) {
        return SUBJECT_GONE.equals(errorCode) || RETRY_EXHAUSTED.equals(errorCode)
                || UNSUPPORTED_COMMENT.equals(errorCode);
    }

    /** 明细是否已经收尾：DONE、CONFLICT，以及带终态错误码的 FAILED。 */
    public static boolean isTerminal(CollectionSyncConflictEntity item) {
        if (item == null || item.getStatus() == null) {
            return true;
        }
        var status = item.getStatus();
        if (CollectionSyncItemStatus.DONE == status || CollectionSyncItemStatus.CONFLICT == status) {
            return true;
        }
        return CollectionSyncItemStatus.FAILED == status && isPermanentErrorCode(item.getErrorCode());
    }
}
