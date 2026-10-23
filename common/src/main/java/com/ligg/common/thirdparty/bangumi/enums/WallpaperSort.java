package com.ligg.common.thirdparty.bangumi.enums;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 壁纸墙排序，仅支持热度、收藏、排名和发行日期。 */
@Getter
@RequiredArgsConstructor
public enum WallpaperSort {
    TRENDS("trends"),
    COLLECTS("collects"),
    RANK("rank"),
    DATE("date");

    @JsonValue
    private final String value;

    @JsonCreator
    public static WallpaperSort fromValue(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        for (WallpaperSort sort : values()) {
            if (sort.value.equalsIgnoreCase(value)) {
                return sort;
            }
        }
        throw new IllegalArgumentException("不支持的壁纸墙排序方式: " + value);
    }
}
