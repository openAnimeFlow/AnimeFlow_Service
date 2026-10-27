package com.ligg.flowclient.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ligg.common.entity.BangumiEpisodeEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface BangumiEpisodeMapper extends BaseMapper<BangumiEpisodeEntity> {

    /** 保留条目内正片的原始集号，分段作品可能从 13、25 等集号开始。 */
    @Select("""
            SELECT id, sort
            FROM bangumi_episode
            WHERE subject_id = #{subjectId} AND type = 0
            ORDER BY sort, id
            """)
    List<BangumiEpisodeEntity> selectMainEpisodes(@Param("subjectId") int subjectId);
}
