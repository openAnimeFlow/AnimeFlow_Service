package com.ligg.flowclient.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ligg.common.entity.UserWallpaperFavoriteEntity;
import com.ligg.flowclient.module.dto.SubjectWallpaperRow;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface UserWallpaperFavoriteMapper extends BaseMapper<UserWallpaperFavoriteEntity> {
    @Insert("""
            insert into user_wallpaper_favorite (user_id, subject_id, status)
            values (#{userId}, #{subjectId}, 1)
            on duplicate key update status = 1
            """)
    int favorite(long userId, int subjectId);

    @Select("""
            SELECT page.subject_id, s.name, s.name_cn, s.`rank`, s.`date`,
                   c.backdrops, c.logos, c.posters
            FROM (
                SELECT id, subject_id, created_at FROM user_wallpaper_favorite
                WHERE user_id = #{userId} AND status = 1
                ORDER BY created_at DESC, id DESC
                LIMIT #{limit} OFFSET #{offset}
            ) page
            LEFT JOIN bangumi_subject s ON s.id = page.subject_id
            LEFT JOIN bangumi_subject_backdrop_cache c ON c.subject_id = page.subject_id
            ORDER BY page.created_at DESC, page.id DESC
            """)
    List<SubjectWallpaperRow> selectFavorites(@Param("userId") long userId,
                                            @Param("limit") int limit,
                                            @Param("offset") long offset);
}
