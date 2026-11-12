package com.ligg.flowclient.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ligg.common.entity.UserWallpaperFavoriteEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserWallpaperFavoriteMapper extends BaseMapper<UserWallpaperFavoriteEntity> {
    @Insert("""
            insert into user_wallpaper_favorite (user_id, subject_id, status)
            values (#{userId}, #{subjectId}, 1)
            on duplicate key update status = 1
            """)
    int favorite(long userId, int subjectId);
}
