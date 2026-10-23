package com.ligg.flowclient.service;

import com.ligg.common.thirdparty.bangumi.enums.WallpaperSort;
import com.ligg.common.utils.Utils;
import com.ligg.common.vo.bangumi.SubjectWallpapersVo;
import com.ligg.flowclient.mapper.BangumiSubjectBackdropCacheMapper;
import com.ligg.flowclient.module.dto.SubjectWallpaperRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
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
    public SubjectWallpapersVo getWallpapers(WallpaperSort sort, int page, int pageSize) {
        long total = backdropCacheMapper.countWallpaperSubjects();
        long offset = (page - 1L) * pageSize;
        List<SubjectWallpaperRow> rows = offset >= total ? List.of()
                : backdropCacheMapper.selectWallpaperSubjects(sort.getValue(), pageSize, offset);

        SubjectWallpapersVo vo = new SubjectWallpapersVo();
        vo.setData(rows.stream().map(this::toItem).toList());
        vo.setPage(page);
        vo.setPageSize(pageSize);
        vo.setTotal(total);
        vo.setTotalPages(total / pageSize + (total % pageSize == 0 ? 0 : 1));
        return vo;
    }

    private SubjectWallpapersVo.Item toItem(SubjectWallpaperRow row) {
        SubjectWallpapersVo.Item item = new SubjectWallpapersVo.Item();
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

    private List<String> readImages(String json, Integer subjectId, String field) {
        if (!StringUtils.hasText(json)) {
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
