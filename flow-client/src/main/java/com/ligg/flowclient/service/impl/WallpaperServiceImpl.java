package com.ligg.flowclient.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ligg.common.entity.UserWallpaperFavoriteEntity;
import com.ligg.common.response.PageResponse;
import com.ligg.common.thirdparty.bangumi.enums.WallpaperSort;
import com.ligg.common.utils.Utils;
import com.ligg.common.vo.bangumi.WallpapersVo;
import com.ligg.flowclient.mapper.BangumiSubjectBackdropCacheMapper;
import com.ligg.flowclient.mapper.UserWallpaperFavoriteMapper;
import com.ligg.flowclient.module.dto.SubjectWallpaperRow;
import com.ligg.flowclient.service.WallpaperService;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class WallpaperServiceImpl implements WallpaperService {
    private final BangumiSubjectBackdropCacheMapper backdropCacheMapper;
    private final ObjectMapper objectMapper;
    private final UserWallpaperFavoriteMapper favoriteMapper;

    @Override
    public void favorite(@NotNull long userId, @NotNull int subjectId) {
        favoriteMapper.favorite(userId, subjectId);
    }

    @Override
    public void unfavorite(@NotNull long userId, @NotNull int subjectId) {
        favoriteMapper.update(null, new LambdaUpdateWrapper<UserWallpaperFavoriteEntity>()
                .eq(UserWallpaperFavoriteEntity::getUserId, userId)
                .eq(UserWallpaperFavoriteEntity::getSubjectId, subjectId)
                .set(UserWallpaperFavoriteEntity::getStatus, 0));
    }

    @Override
    public PageResponse<WallpapersVo> getFavoriteWallpapers(long userId, int page, int pageSize) {
        long total = favoriteMapper.selectCount(
                new LambdaQueryWrapper<UserWallpaperFavoriteEntity>()
                        .eq(UserWallpaperFavoriteEntity::getUserId, userId)
                        .eq(UserWallpaperFavoriteEntity::getStatus, 1)
        );
        long offset = (page - 1L) * pageSize;
        List<SubjectWallpaperRow> rows = offset >= total ? List.of()
                : favoriteMapper.selectFavorites(userId, pageSize, offset);
        List<WallpapersVo> items = rows.stream().map(this::toItem).toList();
        items.forEach(item -> item.setFavorite(true));
        return new PageResponse<>(items, page, total);
    }

    /** 只读取已缓存的图片 */
    @Override
    public PageResponse<WallpapersVo> getWallpapers(WallpaperSort sort, @Nullable String keyword, int page, int pageSize,
                                                   @Nullable Long userId) {
        long total = backdropCacheMapper.countWallpaperSubjects(keyword);
        long offset = (page - 1L) * pageSize;
        List<SubjectWallpaperRow> rows = offset >= total ? List.of()
                : backdropCacheMapper.selectWallpaperSubjects(sort.getValue(), keyword, pageSize, offset);

        return toPage(rows, page, total, userId);
    }

    /** 只推荐直接关联或标签相似且有缓存壁纸的番剧；目标不存在时返回空分页。 */
    @Override
    public PageResponse<WallpapersVo> getRecommendedWallpapers(int subjectId, int page, int pageSize, @Nullable Long userId) {
        long total = backdropCacheMapper.countRecommendedWallpaperSubjects(subjectId);
        long offset = (page - 1L) * pageSize;
        List<SubjectWallpaperRow> rows = offset >= total ? List.of()
                : backdropCacheMapper.selectRecommendedWallpaperSubjects(subjectId, pageSize, offset);
        return toPage(rows, page, total, userId);
    }

    private PageResponse<WallpapersVo> toPage(List<SubjectWallpaperRow> rows, int page, long total, @Nullable Long userId) {
        PageResponse<WallpapersVo> result = new PageResponse<>(rows.stream().map(this::toItem).toList(), page, total);
        if (userId != null && !rows.isEmpty()) {
            List<Integer> subjectIds = rows.stream().map(SubjectWallpaperRow::getSubjectId).toList();
            Set<Integer> favorites = favoriteMapper.selectList(new LambdaQueryWrapper<UserWallpaperFavoriteEntity>()
                            .select(UserWallpaperFavoriteEntity::getSubjectId)
                            .eq(UserWallpaperFavoriteEntity::getUserId, userId)
                            .eq(UserWallpaperFavoriteEntity::getStatus, 1)
                            .in(UserWallpaperFavoriteEntity::getSubjectId, subjectIds))
                    .stream().map(UserWallpaperFavoriteEntity::getSubjectId).collect(Collectors.toSet());
            result.data().forEach(item -> item.setFavorite(favorites.contains(item.getSubjectId())));
        }
        return result;
    }

    private WallpapersVo toItem(SubjectWallpaperRow row) {
        WallpapersVo item = new WallpapersVo();
        item.setSubjectId(row.getSubjectId());
        item.setName(row.getName());
        item.setNameCn(row.getNameCn() == null ? "" : row.getNameCn());
        item.setRank(row.getRank());
        item.setDate(row.getDate());
        item.setBackdrops(readImages(row.getBackdrops(), row.getSubjectId(), "backdrops"));
        item.setLogos(readImages(row.getLogos(), row.getSubjectId(), "logos"));
        item.setPosters(readImages(row.getPosters(), row.getSubjectId(), "posters"));
        return item;
    }

    private List<String> readImages(@Nullable String json, @Nullable Integer subjectId, String field) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            List<String> urls = objectMapper.readValue(json, new TypeReference<>() {
            });
            return urls == null ? List.of() : urls.stream()
                    .filter(StringUtils::hasText)
                    .map(Utils::imgUrlToWsrvCdn)
                    .toList();
        } catch (JacksonException e) {
            log.warn("读取壁纸墙图片失败, subjectId={}, field={}", subjectId, field, e);
            return List.of();
        }
    }
}
