package com.ligg.flowclient.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface BangumiSubjectPeopleMapper {

    Integer countCharacters(@Param("subjectId") int subjectId, @Param("type") Integer type);

    List<CharacterRow> selectCharacters(@Param("subjectId") int subjectId, @Param("type") Integer type,
                                        @Param("limit") int limit, @Param("offset") int offset);

    List<CastRow> selectCasts(@Param("subjectId") int subjectId, @Param("ids") List<Integer> ids);

    void fillCharacterCover(@Param("id") int id, @Param("cover") String cover);

    void fillPersonCover(@Param("id") int id, @Param("cover") String cover);

    void fillCharacterFlags(@Param("id") int id, @Param("locked") Boolean locked, @Param("nsfw") Boolean nsfw);

    void fillPersonFlags(@Param("id") int id, @Param("locked") Boolean locked, @Param("nsfw") Boolean nsfw);

    Integer countPeople(@Param("subjectId") int subjectId);

    int claimStaffPersonBackfill(@Param("ids") List<Integer> ids);

    int claimStaffPositionBackfill(@Param("subjectId") int subjectId, @Param("ids") List<Integer> ids);

    List<StaffRow> selectPeople(@Param("subjectId") int subjectId, @Param("limit") int limit,
                               @Param("offset") int offset);

    List<PositionRow> selectPositions(@Param("subjectId") int subjectId, @Param("ids") List<Integer> ids);

    void fillPositionDetails(@Param("subjectId") int subjectId, @Param("personId") int personId,
                             @Param("position") int position, @Param("details") String details);

    record CharacterRow(int characterId, int type, int sortOrder, String name,
                        Integer role, String infobox, Integer comments, String cover, String summary,
                        Boolean locked, Boolean nsfw) {
    }

    record CastRow(int characterId, int personId, int relation, String relationSummary, String name,
                   Integer type, String infobox, String career, Integer comments, String cover, String summary,
                        Boolean locked, Boolean nsfw) {
    }

    record StaffRow(int id, String name, int type, String infobox, String career, int comments,
                    String cover, Boolean locked, Boolean nsfw) {
    }

    record PositionRow(int personId, int position, String appearEps, String positionDetails) {
    }
}
