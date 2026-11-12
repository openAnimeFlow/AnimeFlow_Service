package com.ligg.flowclient.controller;

import com.ligg.common.response.PageResponse;
import com.ligg.common.response.Result;
import com.ligg.common.exception.LoginExpiredException;
import com.ligg.common.statuenum.ResponseCode;
import com.ligg.common.thirdparty.bangumi.enums.WallpaperSort;
import com.ligg.common.vo.bangumi.WallpapersVo;
import com.ligg.flowclient.service.WallpaperService;
import com.ligg.flowclient.service.JwtTokenService;
import com.ligg.flowclient.interceptor.AuthorizationInterceptor;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.validation.annotation.Validated;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;


/**
 * 壁纸
 */
@Validated
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/wallpapers")
public class WallpapersController {
    private final WallpaperService wallpaperService;
    private final JwtTokenService jwtTokenService;

    /** 用户收藏的壁纸 */
    @GetMapping("/favorites")
    public Result<PageResponse<WallpapersVo>> favorites(
            @RequestAttribute(AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE) String accessToken,
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "参数不合法") int page,
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "参数不合法") @Max(value = 50, message = "参数不合法") int pageSize) {
        return Result.success(ResponseCode.SUCCESS,
                wallpaperService.getFavoriteWallpapers(jwtTokenService.validateAccessToken(accessToken), page, pageSize));
    }

    /** 收藏当前用户的壁纸 */
    @PutMapping("/favorites/{subjectId}")
    public Result<String> favorite(
            @RequestAttribute(AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE) String accessToken,
            @PathVariable @Min(value = 1, message = "参数不合法") int subjectId) {
        wallpaperService.favorite(jwtTokenService.validateAccessToken(accessToken), subjectId);
        return Result.success();
    }

    /** 取消当前用户的壁纸集合收藏。 */
    @DeleteMapping("/favorites/{subjectId}")
    public Result<String> unfavorite(
            @RequestAttribute(AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE) String accessToken,
            @PathVariable @Min(value = 1, message = "参数不合法") int subjectId) {
        wallpaperService.unfavorite(jwtTokenService.validateAccessToken(accessToken), subjectId);
        return Result.success();
    }

    /** 壁纸推荐 */
    @GetMapping("/recommend")
    public Result<PageResponse<WallpapersVo>> recommend(
            @RequestAttribute(name = AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE, required = false)
            @Nullable String accessToken,
            @RequestParam("subjectId") @Min(value = 1, message = "参数不合法") int subjectId,
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "参数不合法") int page,
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "参数不合法") @Max(value = 50, message = "参数不合法") int pageSize) {
        return Result.success(ResponseCode.SUCCESS,
                wallpaperService.getRecommendedWallpapers(subjectId, page, pageSize, optionalUserId(accessToken)));
    }

    /**
     * 获取壁纸
     */
    @GetMapping
    public Result<PageResponse<WallpapersVo>> wallpapers(
            @RequestAttribute(name = AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE, required = false)
            @Nullable String accessToken,
            @RequestParam(defaultValue = "trends") @NotNull(message = "参数不合法") WallpaperSort sort,
            @RequestParam(required = false) @Nullable String keyword,
            @RequestParam(defaultValue = "1") @Min(value = 1, message = "参数不合法") int page,
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "参数不合法") @Max(value = 50, message = "参数不合法") int pageSize) {
        return Result.success(ResponseCode.SUCCESS, wallpaperService.getWallpapers(sort, keyword, page, pageSize, optionalUserId(accessToken)));
    }

    private Long optionalUserId(@Nullable String accessToken) {
        if (StringUtils.hasText(accessToken)) {
            try {
                return jwtTokenService.validateAccessToken(accessToken);
            } catch (LoginExpiredException ignored) {
                // 与其他可选登录接口一致，令牌失效时按匿名访问。
            }
        }
        return null;
    }
}
