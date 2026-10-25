package com.ligg.common.response;

import java.util.List;

/**
 * 通用分页响应
 *
 * @param data 当前页数据
 * @param page 当前页码，从 1 开始
 * @param total 符合查询条件的总条数
 * @param <T> 单条数据类型
 */
public record PageResponse<T>(List<T> data, int page, long total) {
}
