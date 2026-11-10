package com.ligg.common.exception;

import lombok.Getter;

/**
 * Bangumi 上游明确返回 404/410：条目已被删除或合并到另一个不存在的条目。
 */
@Getter
public class BangumiResourceGoneException extends BangumiUpstreamException {

    private final int statusCode;

    public BangumiResourceGoneException(int statusCode, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    /** 判断异常链上是否出现过“上游资源已消失”，用于把包装后的异常还原为终态。 */
    public static boolean isGone(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof BangumiResourceGoneException) {
                return true;
            }
        }
        return false;
    }
}
