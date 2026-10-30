/**
 * @author Ligg
 * @date 2026/5/31 04:18
 */
package com.ligg.flowclient.controller.bangumi;

import com.ligg.api.bangumiapi.BangumiClient;
import com.ligg.common.constants.BangumiConstants;
import com.ligg.common.entity.UserOauthEntity;
import com.ligg.common.exception.LoginExpiredException;
import com.ligg.common.response.Result;
import com.ligg.common.statuenum.ResponseCode;
import com.ligg.common.thirdparty.bangumi.enums.SubjectBrowseSort;
import com.ligg.common.thirdparty.bangumi.response.*;
import com.ligg.common.utils.Utils;
import com.ligg.common.vo.bangumi.*;
import com.ligg.flowclient.interceptor.AuthorizationInterceptor;
import com.ligg.flowclient.service.*;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

@Slf4j
@Validated
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/bangumi/subjects")
public class SubjectsController {

    private final BangumiClient bangumiClient;
    private final CacheService cacheService;
    private final BangumiService bangumiService;
    private final JwtTokenService jwtTokenService;
    private final BangumiOAuthTokenService bangumiOAuthTokenService;
    private final BangumiOAuthExecutor bangumiOAuthExecutor;

    /**
     * 条目章节列表。
     * 对应 Bangumi {@code GET /p1/subjects/{id}/episodes}，不做 Redis 缓存。
     *
     * @param subjectId 条目 ID
     * @param limit     每页条数
     * @param offset    偏移量
     */
    @GetMapping("/{subjectId}/episodes")
    public Result<SubjectEpisodesVo> subjectEpisodes(
            @NotNull @PathVariable int subjectId,
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") int offset,
            @RequestAttribute(name = AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE, required = false)
            String flowAccessToken) {
        long userId = 0;
        if (StringUtils.hasText(flowAccessToken)) {
            try {
                userId = jwtTokenService.validateAccessToken(flowAccessToken);
            } catch (LoginExpiredException ignored) {
                // token 无效时回退匿名访问
            }
        }
        SubjectEpisodesDto dto = bangumiService.getEpisodes(subjectId, limit, offset, userId);
        if (dto.getData() != null) {
            dto.getData().stream().filter(Objects::nonNull)
                    .forEach(episode -> episode.setCover(Utils.imgUrlToWsrvCdn(episode.getCover())));
        }
        SubjectEpisodesVo vo = new SubjectEpisodesVo();
        BeanUtils.copyProperties(dto, vo);
        return Result.success(ResponseCode.SUCCESS, vo);
    }

    /**
     * 条目预览图。
     */
    @GetMapping("/{subjectId}/stills")
    public Result<List<String>> subjectStills(@Min(1) @PathVariable int subjectId) {
        List<String> subjectStills = bangumiService.getSubjectStills(subjectId).stream()
                .map(Utils::imgUrlToWsrvCdn)
                .toList();
        return Result.success(ResponseCode.SUCCESS, subjectStills);
    }

    /**
     * 条目角色与声优列表。
     * 对应 Bangumi {@code GET /p1/subjects/{id}/characters}；前 10 页走缓存。
     *
     * @param subjectId 条目 ID
     * @param limit     每页条数，默认 10
     * @param offset    偏移量，默认 0
     * @param type      角色类型筛选，可选
     */
    @GetMapping("/{subjectId}/characters")
    public Result<SubjectCharactersVo> subjectCharacters(
            @NotNull @PathVariable int subjectId,
            @RequestParam(defaultValue = "10") int limit,
            @RequestParam(defaultValue = "0") int offset,
            @RequestAttribute(name = AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE, required = false) String flowAccessToken,
            @RequestParam(required = false) Integer type) {
        final UserOauthEntity oauth = resolveBangumiOauth(flowAccessToken);
        Supplier<SubjectCharactersVo> loader = () -> {
            SubjectCharactersDto dto;
            if (oauth != null) {
                dto = bangumiOAuthExecutor.execute(oauth,
                        token -> bangumiClient.getSubjectCharacters(token, subjectId, limit, offset, type));
            } else {
                dto = bangumiClient.getSubjectCharacters(null, subjectId, limit, offset, type);
            }
            if (dto.getData() != null) {
                for (SubjectCharactersDto.Item item : dto.getData()) {
                    if (item == null) {
                        continue;
                    }
                    if (item.getCharacter() != null) {
                        Utils.applyWsrvCdnInPlace(item.getCharacter().getImages());
                    }
                    if (item.getCasts() != null) {
                        for (SubjectCharactersDto.Cast cast : item.getCasts()) {
                            if (cast != null && cast.getPerson() != null) {
                                Utils.applyWsrvCdnInPlace(cast.getPerson().getImages());
                            }
                        }
                    }
                }
            }
            SubjectCharactersVo vo = new SubjectCharactersVo();
            BeanUtils.copyProperties(dto, vo);
            return vo;
        };
        if (limit > 0 && offset / limit + 1 <= BangumiConstants.BANGUMI_SUBJECT_CHARACTERS_MAX_CACHE_PAGE) {
            String typeKey = type != null ? type.toString() : "none";
            String cacheKey = BangumiConstants.BANGUMI_SUBJECT_CHARACTERS_CACHE_KEY_PREFIX + ':' + subjectId
                    + ':' + typeKey + ':' + limit + ':' + offset;
            SubjectCharactersVo vo = cacheService.getOrLoad(
                    cacheKey,
                    SubjectCharactersVo.class,
                    BangumiConstants.BANGUMI_SUBJECT_CHARACTERS_CACHE_TTL_SECONDS,
                    "获取条目角色超时，请稍后重试",
                    "获取条目角色被中断",
                    loader,
                    () -> log.info("条目角色(命中缓存), subjectId={}, type={}, limit={}, offset={}",
                            subjectId, type, limit, offset));
            return Result.success(ResponseCode.SUCCESS, vo);
        }
        return Result.success(ResponseCode.SUCCESS, loader.get());
    }

    /**
     * 条目制作人员列表。
     * 对应 Bangumi {@code GET /p1/subjects/{id}/staffs/persons}；前 10 页走缓存。
     *
     * @param subjectId 条目 ID
     * @param limit     每页条数，默认 10
     * @param offset    偏移量，默认 0
     */
    @GetMapping("/{subjectId}/staffs/persons")
    public Result<SubjectStaffPersonsVo> subjectStaffPersons(
            @NotNull @PathVariable int subjectId,
            @RequestAttribute(name = AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE, required = false) String flowAccessToken,
            @RequestParam(defaultValue = "10") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        final UserOauthEntity oauth = resolveBangumiOauth(flowAccessToken);
        Supplier<SubjectStaffPersonsVo> loader = () -> {
            SubjectStaffPersonsDto dto;
            if (oauth != null) {
                dto = bangumiOAuthExecutor.execute(oauth,
                        token -> bangumiClient.getSubjectStaffPersons(token, subjectId, limit, offset));
            } else {
                dto = bangumiClient.getSubjectStaffPersons(null, subjectId, limit, offset);
            }
            if (dto.getData() != null) {
                for (SubjectStaffPersonsDto.Item item : dto.getData()) {
                    if (item != null && item.getStaff() != null) {
                        Utils.applyWsrvCdnInPlace(item.getStaff().getImages());
                    }
                }
            }
            SubjectStaffPersonsVo vo = new SubjectStaffPersonsVo();
            BeanUtils.copyProperties(dto, vo);
            return vo;
        };
        if (limit > 0 && offset / limit + 1 <= BangumiConstants.BANGUMI_SUBJECT_STAFF_PERSONS_MAX_CACHE_PAGE) {
            String cacheKey = BangumiConstants.BANGUMI_SUBJECT_STAFF_PERSONS_CACHE_KEY_PREFIX + ':' + subjectId
                    + ':' + limit + ':' + offset;
            SubjectStaffPersonsVo vo = cacheService.getOrLoad(
                    cacheKey,
                    SubjectStaffPersonsVo.class,
                    BangumiConstants.BANGUMI_SUBJECT_STAFF_PERSONS_CACHE_TTL_SECONDS,
                    "获取条目制作人员超时，请稍后重试",
                    "获取条目制作人员被中断",
                    loader,
                    () -> log.info("条目制作人员(命中缓存), subjectId={}, limit={}, offset={}",
                            subjectId, limit, offset));
            return Result.success(ResponseCode.SUCCESS, vo);
        }
        return Result.success(ResponseCode.SUCCESS, loader.get());
    }

    /**
     * 条目评论列表。
     * 对应 Bangumi {@code GET /p1/subjects/{id}/comments}；前 10 页走缓存。
     *
     * @param subjectId 条目 ID
     * @param limit     每页条数，默认 20
     * @param offset    偏移量，默认 0
     */
    @GetMapping("/{subjectId}/comments")
    public Result<SubjectCommentsVo> subjectComments(
            @NotNull @PathVariable int subjectId,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(defaultValue = "0") int offset,
            @RequestAttribute(name = AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE, required = false) String flowAccessToken
    ) {
        final UserOauthEntity oauth = resolveBangumiOauth(flowAccessToken);
        Supplier<SubjectCommentsVo> loader = () -> {
            SubjectCommentsDto dto;
            if (oauth != null) {
                dto = bangumiOAuthExecutor.execute(oauth,
                        token -> bangumiClient.getSubjectComments(token, subjectId, limit, offset));
            } else {
                dto = bangumiClient.getSubjectComments(null, subjectId, limit, offset);
            }
            if (dto.getData() != null) {
                for (SubjectCommentsDto.Comment comment : dto.getData()) {
                    if (comment != null && comment.getUser() != null) {
                        Utils.applyWsrvCdnInPlace(comment.getUser().getAvatar());
                    }
                }
            }
            SubjectCommentsVo vo = new SubjectCommentsVo();
            BeanUtils.copyProperties(dto, vo);
            return vo;
        };
        if (limit > 0 && offset / limit + 1 <= BangumiConstants.BANGUMI_SUBJECT_COMMENTS_MAX_CACHE_PAGE) {
            String cacheKey = BangumiConstants.BANGUMI_SUBJECT_COMMENTS_CACHE_KEY_PREFIX + ':' + subjectId
                    + ':' + limit + ':' + offset;
            SubjectCommentsVo vo = cacheService.getOrLoad(
                    cacheKey,
                    SubjectCommentsVo.class,
                    BangumiConstants.BANGUMI_SUBJECT_COMMENTS_CACHE_TTL_SECONDS,
                    "获取条目评论超时，请稍后重试",
                    "获取条目评论被中断",
                    loader,
                    () -> log.info("条目评论(命中缓存), subjectId={}, limit={}, offset={}",
                            subjectId, limit, offset));
            return Result.success(ResponseCode.SUCCESS, vo);
        }
        return Result.success(ResponseCode.SUCCESS, loader.get());
    }

    /**
     * 条目关联列表
     *
     * @param subjectId 条目 ID
     * @param limit     每页条数，默认 20
     * @param offset    偏移量，默认 0
     */
    @GetMapping("/{subjectId}/relations")
    public Result<SubjectRelationsVo> subjectRelationsLocal(
            @NotNull @PathVariable int subjectId,
            @RequestParam(defaultValue = "2") int type,
            @RequestParam(defaultValue = "20") int limit,
            @RequestParam(defaultValue = "0") int offset,
            @RequestAttribute(name = AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE, required = false) String flowAccessToken) {
        UserOauthEntity oauth = resolveBangumiOauth(flowAccessToken);
        SubjectRelationsVo vo;
        if (oauth != null) {
            vo = bangumiOAuthExecutor.execute(oauth,
                    token -> bangumiService.getRelatedSubjects(subjectId, limit, offset, type, token));
        } else {
            vo = bangumiService.getRelatedSubjects(subjectId, limit, offset, type, null);
        }
        if (vo.getData() != null) {
            for (SubjectRelationsVo.Item item : vo.getData()) {
                if (item != null && item.getSubject() != null) {
                    Utils.applyWsrvCdnInPlace(item.getSubject().getImages());
                }
            }
        }
        return Result.success(ResponseCode.SUCCESS, vo);
    }

    /**
     * 条目推荐列表。
     *
     * @param subjectId 条目 ID
     */
    @GetMapping("/{subjectId}/recommendations")
    public Result<SubjectsVo> subjectRecommendations(@NotNull @PathVariable int subjectId) {
        return Result.success(ResponseCode.SUCCESS, bangumiService.getRecommendedSubjects(subjectId));
    }

    /**
     * 条目浏览列表。
     * 前 30 页使用 Redis 缓存，缓存键包含全部筛选条件；缓存未命中时由 CacheService
     * 负责分布式互斥和空结果缓存，过期时间加入随机抖动以降低缓存雪崩风险。
     *
     * @param sort  排序方式，默认 rank
     * @param page  页码，从 1 开始，超过 100 页返回空列表
     * @param type  条目类型，默认 2（动画）
     * @param year  放送年份，可选
     * @param month 放送月份，可选
     * @param useImageCdn 是否转换图片 CDN，默认 true
     */
    @GetMapping
    public Result<SubjectsVo> subjects(
            @RequestParam(defaultValue = "rank") @NotNull(message = "参数不合法") SubjectBrowseSort sort,
            @RequestParam(defaultValue = "1")
            @Min(value = 1, message = "参数不合法") int page,
            @RequestParam(defaultValue = "2") int type,
            @RequestParam(required = false)
            @Min(value = 1, message = "参数不合法")
            @Max(value = 9999, message = "参数不合法") Integer year,
            @RequestParam(required = false)
            @Min(value = 1, message = "参数不合法")
            @Max(value = 12, message = "参数不合法") Integer month,
            @RequestParam(name = "useImageCdn", defaultValue = "true") boolean useImageCdn) {
        Supplier<SubjectsVo> loader = () -> bangumiService.getSubjects(sort, page, type, year, month, useImageCdn);
        if (page <= BangumiConstants.BANGUMI_SUBJECTS_MAX_CACHE_PAGE) {
            String yearKey = year != null ? year.toString() : "none";
            String monthKey = month != null ? month.toString() : "none";
            String cacheKey = BangumiConstants.BANGUMI_SUBJECTS_CACHE_KEY_PREFIX + ':' + sort.getValue() + ':' + type + ':'
                    + yearKey + ':' + monthKey + ":page:" + page + (useImageCdn ? "" : ":original");
            long ttlSeconds = BangumiConstants.BANGUMI_SUBJECTS_CACHE_TTL_SECONDS
                    + ThreadLocalRandom.current().nextLong(
                    BangumiConstants.BANGUMI_SUBJECTS_CACHE_TTL_JITTER_SECONDS + 1);
            SubjectsVo vo = cacheService.getOrLoad(
                    cacheKey,
                    SubjectsVo.class,
                    ttlSeconds,
                    "获取条目列表超时，请稍后重试",
                    "获取条目列表被中断",
                    loader,
                    () -> log.info("条目列表(命中缓存), sort={}, page={}, type={}, year={}, month={}",
                            sort, page, type, year, month));
            return Result.success(ResponseCode.SUCCESS, vo);
        }
        return Result.success(ResponseCode.SUCCESS,
                loader.get());
    }

    /**
     * 条目详情。
     * 登录用户返回收藏信息。
     *
     * @param subjectId       Bangumi 条目 ID
     * @param flowAccessToken 可选 Flow JWT（Bearer）
     * @param useImageCdn 是否转换图片 CDN，默认 true
     */
    @GetMapping("/{subjectId}")
    public Result<SubjectDetailVo> subjectDetail(
            @NotNull @PathVariable int subjectId,
            @RequestAttribute(name = AuthorizationInterceptor.ACCESS_TOKEN_REQUEST_ATTRIBUTE, required = false)
            String flowAccessToken,
            @RequestParam(name = "useImageCdn", defaultValue = "true") boolean useImageCdn) {
        long userId = 0;
        if (StringUtils.hasText(flowAccessToken)) {
            try {
                userId = jwtTokenService.validateAccessToken(flowAccessToken);
            } catch (LoginExpiredException ignored) {
                // 未登录，回退公开访问
            }
        }
        return Result.success(ResponseCode.SUCCESS, bangumiService.getSubjectInfo(subjectId, userId, useImageCdn));
    }

    /**
     * 从 Flow JWT 中解析 Bangumi OAuth 实体。
     * token 无效或未绑定 Bangumi 时返回 {@code null}，回退公开访问。
     */
    private UserOauthEntity resolveBangumiOauth(String flowAccessToken) {
        if (flowAccessToken == null) {
            return null;
        }
        try {
            Long userId = jwtTokenService.validateAccessToken(flowAccessToken);
            return bangumiOAuthTokenService.findBangumiOauth(userId);
        } catch (LoginExpiredException ignored) {
            // token 无效或未绑定 Bangumi，回退公开访问
        }
        return null;
    }
}
