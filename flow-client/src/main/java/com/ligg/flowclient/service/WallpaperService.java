package com.ligg.flowclient.service;

import com.ligg.common.response.PageResponse;
import com.ligg.common.thirdparty.bangumi.enums.WallpaperSort;
import com.ligg.common.vo.bangumi.WallpapersVo;
import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.Nullable;

public interface WallpaperService {
    PageResponse<WallpapersVo> getWallpapers(WallpaperSort sort, @Nullable String keyword, int page, int pageSize,
                                            @Nullable Long userId);

    PageResponse<WallpapersVo> getRecommendedWallpapers(int subjectId, int page, int pageSize, @Nullable Long userId);

    PageResponse<WallpapersVo> getFavoriteWallpapers(long userId, int page, int pageSize);

    void favorite(@NotNull long userId, @NotNull int subjectId);

    void unfavorite(@NotNull long userId, @NotNull int subjectId);

}
