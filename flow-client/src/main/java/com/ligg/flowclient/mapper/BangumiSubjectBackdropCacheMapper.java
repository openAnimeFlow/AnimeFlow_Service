package com.ligg.flowclient.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ligg.common.entity.BangumiSubjectBackdropCacheEntity;
import com.ligg.flowclient.module.dto.SubjectWallpaperRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface BangumiSubjectBackdropCacheMapper extends BaseMapper<BangumiSubjectBackdropCacheEntity> {
    long countWallpaperSubjects(@Param("keyword") String keyword);

    long countRecommendedWallpaperSubjects(@Param("subjectId") int subjectId);

    List<SubjectWallpaperRow> selectRecommendedWallpaperSubjects(@Param("subjectId") int subjectId,
                                                                @Param("limit") int limit,
                                                                @Param("offset") long offset);

    List<SubjectWallpaperRow> selectWallpaperSubjects(@Param("sort") String sort,
                                                     @Param("keyword") String keyword,
                                                     @Param("limit") int limit,
                                                     @Param("offset") long offset);
}
