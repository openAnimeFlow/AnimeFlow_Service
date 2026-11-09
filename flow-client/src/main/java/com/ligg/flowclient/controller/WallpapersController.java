package com.ligg.flowclient.controller;

import com.ligg.common.response.PageResponse;
import com.ligg.common.response.Result;
import com.ligg.common.statuenum.ResponseCode;
import com.ligg.common.thirdparty.bangumi.enums.WallpaperSort;
import com.ligg.common.vo.bangumi.SubjectWallpapersVo;
import com.ligg.flowclient.service.SubjectWallpaperService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;


/**
 * 壁纸
 */
@Validated
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/wallpapers")
public class WallpapersController {
    private final SubjectWallpaperService wallpaperService;

    /** 壁纸推荐的 */
    @GetMapping("/recommend")
    public Result<PageResponse<SubjectWallpapersVo>> recommend(
            @RequestParam("subjectId") @Min(value = 1, message = "参数不合法") int subjectId,
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "参数不合法") int page,
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "参数不合法") @Max(value = 50, message = "参数不合法") int pageSize) {
        return Result.success(ResponseCode.SUCCESS,
                wallpaperService.getRecommendedWallpapers(subjectId, page, pageSize));
    }

    /**
     * 获取壁纸
     */
    @GetMapping
    public Result<PageResponse<SubjectWallpapersVo>> wallpapers(
            @RequestParam(defaultValue = "trends") @NotNull(message = "参数不合法") WallpaperSort sort,
            @RequestParam(required = false) @Nullable String keyword,
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "参数不合法") int page,
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "参数不合法") @Max(value = 50, message = "参数不合法") int pageSize) {
        return Result.success(ResponseCode.SUCCESS, wallpaperService.getWallpapers(sort, keyword, page, pageSize));
    }
}
