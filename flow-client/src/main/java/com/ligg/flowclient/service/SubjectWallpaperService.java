package com.ligg.flowclient.service;

import com.ligg.common.response.PageResponse;
import com.ligg.common.thirdparty.bangumi.enums.WallpaperSort;
import com.ligg.common.utils.Utils;
import com.ligg.common.vo.bangumi.SubjectWallpapersVo;
import com.ligg.flowclient.mapper.BangumiSubjectBackdropCacheMapper;
import com.ligg.flowclient.module.dto.SubjectWallpaperRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class SubjectWallpaperService {
    private final BangumiSubjectBackdropCacheMapper backdropCacheMapper;
    private final ObjectMapper objectMapper;

    /** 只读取已缓存的图片 */
    public PageResponse<SubjectWallpapersVo> getWallpapers(WallpaperSort sort, @Nullable String keyword, int page, int pageSize) {
        long total = backdropCacheMapper.countWallpaperSubjects(keyword);
        long offset = (page - 1L) * pageSize;
        List<SubjectWallpaperRow> rows = offset >= total ? List.of()
                : backdropCacheMapper.selectWallpaperSubjects(sort.getValue(), keyword, pageSize, offset);

        return toPage(rows, page, total);
    }

    /** 只推荐直接关联或标签相似且有缓存壁纸的番剧；目标不存在时返回空分页。 */
    public PageResponse<SubjectWallpapersVo> getRecommendedWallpapers(int subjectId, int page, int pageSize) {
        long total = backdropCacheMapper.countRecommendedWallpaperSubjects(subjectId);
        long offset = (page - 1L) * pageSize;
        List<SubjectWallpaperRow> rows = offset >= total ? List.of()
                : backdropCacheMapper.selectRecommendedWallpaperSubjects(subjectId, pageSize, offset);
        return toPage(rows, page, total);
    }

    private PageResponse<SubjectWallpapersVo> toPage(List<SubjectWallpaperRow> rows, int page, long total) {
        return new PageResponse<>(rows.stream().map(this::toItem).toList(), page, total);
    }

    private SubjectWallpapersVo toItem(SubjectWallpaperRow row) {
        SubjectWallpapersVo item = new SubjectWallpapersVo();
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
            List<String> urls = objectMapper.readValue(json, new TypeReference<List<String>>() { });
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
