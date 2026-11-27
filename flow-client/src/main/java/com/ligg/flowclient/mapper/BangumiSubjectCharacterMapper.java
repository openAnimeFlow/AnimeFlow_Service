package com.ligg.flowclient.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface BangumiSubjectCharacterMapper {

    Integer countCharacters(@Param("subjectId") int subjectId, @Param("type") Integer type);

    List<CharacterRow> selectCharacters(@Param("subjectId") int subjectId, @Param("type") Integer type,
                                        @Param("limit") int limit, @Param("offset") int offset);

    List<CastRow> selectCasts(@Param("subjectId") int subjectId, @Param("ids") List<Integer> ids);

    void fillCharacterCover(@Param("id") int id, @Param("cover") String cover);

    void fillPersonCover(@Param("id") int id, @Param("cover") String cover);

    void fillCharacterFlags(@Param("id") int id, @Param("locked") Boolean locked, @Param("nsfw") Boolean nsfw);

    void fillPersonFlags(@Param("id") int id, @Param("locked") Boolean locked, @Param("nsfw") Boolean nsfw);

    record CharacterRow(int characterId, int type, int sortOrder, String name,
                        Integer role, String infobox, Integer comments, String cover, String summary,
                        Boolean locked, Boolean nsfw) {
    }

    record CastRow(int characterId, int personId, int relation, String relationSummary, String name,
                   Integer type, String infobox, String career, Integer comments, String cover, String summary,
                        Boolean locked, Boolean nsfw) {
    }
}
