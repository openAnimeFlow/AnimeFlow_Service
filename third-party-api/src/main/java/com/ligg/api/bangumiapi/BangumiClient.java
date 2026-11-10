/**
 * @author Ligg
 * @date 2026/5/5 10:59
 */
package com.ligg.api.bangumiapi;

import com.ligg.common.thirdparty.bangumi.enums.SubjectBrowseSort;
import com.ligg.common.thirdparty.bangumi.request.SearchSubjectsBody;
import com.ligg.common.thirdparty.bangumi.request.UpdateCollectionBody;
import com.ligg.common.thirdparty.bangumi.response.CharacterCommentsDto;
import com.ligg.common.thirdparty.bangumi.response.CharacterCastsDto;
import com.ligg.common.thirdparty.bangumi.response.CharacterDetailDto;
import com.ligg.common.thirdparty.bangumi.response.CalendarDto;
import com.ligg.common.thirdparty.bangumi.response.EpisodeCommentDto;
import com.ligg.common.thirdparty.bangumi.response.SubjectDetailDto;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto;
import com.ligg.common.thirdparty.bangumi.response.SubjectEpisodesDto;
import com.ligg.common.thirdparty.bangumi.response.SubjectCommentsDto;
import com.ligg.common.thirdparty.bangumi.response.SubjectRelationsDto;
import com.ligg.common.thirdparty.bangumi.response.SubjectStaffPersonsDto;
import org.jspecify.annotations.NonNull;
import com.ligg.common.thirdparty.bangumi.response.SubjectsDto;
import com.ligg.common.thirdparty.bangumi.response.TrendingSubjectsDto;
import com.ligg.common.thirdparty.bangumi.response.UserCollectionsDto;
import com.ligg.common.thirdparty.bangumi.response.UserProfileDto;
import com.ligg.common.vo.BangumiUserinfoVO;

import java.util.List;

public interface BangumiClient {
    /**
     * 获取当前用户信息
     */
    BangumiUserinfoVO getMe(String accessToken);

    /**
     * 获取每日放送
     */
    CalendarDto getCalendar();

    /**
     * 获取趋势条目
     *
     * @param type   条目类型，2=动画
     * @param limit  每页条数
     * @param offset 偏移量
     */
    TrendingSubjectsDto getTrendingSubjects(int type, int limit, int offset);

    /**
     * 获取条目列表
     *
     * @param sort  排序方式，如 rank
     * @param page  页码，从 1 开始
     * @param type  条目类型，2=动画
     * @param year  放送年份，可为空
     * @param month 放送月份，可为空
     */
    SubjectsDto getSubjects(SubjectBrowseSort sort, int page, int type, Integer year, Integer month);

    /**
     * 搜索条目；{@code accessToken} 为空时不带 Bearer，响应不含 {@code interest}。
     */
    SubjectsDto searchSubjects(SearchSubjectsBody body, int limit, int offset, String accessToken);

    /**
     * 获取条目详情；{@code accessToken} 为空时不带 Bearer，响应不含 {@code interest}。
     */
    SubjectDetailDto getSubject(int subjectId, String accessToken);

    /**
     * 获取条目章节列表
     */
    SubjectEpisodesDto getSubjectEpisodes(int subjectId, int limit, int offset);

    /**
     * 获取条目角色列表
     *
     * @param type 角色类型筛选，可为空
     */
    SubjectCharactersDto getSubjectCharacters(String bgmToken, int subjectId, int limit, int offset, Integer type);

    /**
     * 获取角色详情
     */
    CharacterDetailDto getCharacter(int characterId);

    /**
     * 获取角色吐槽列表
     */
    CharacterCommentsDto getCharacterComments(int characterId, int limit, int offset);

    /**
     * 获取角色出演作品列表
     *
     * @param subjectType 条目类型筛选，2=动画，可为空
     */
    CharacterCastsDto getCharacterCasts(int characterId, int limit, int offset, Integer subjectType);

    /**
     * 获取条目制作人员列表
     */
    SubjectStaffPersonsDto getSubjectStaffPersons(String bgmToken, int subjectId, int limit, int offset);

    /**
     * 获取条目评论列表
     */
    SubjectCommentsDto getSubjectComments(String bgmToken, int subjectId, int limit, int offset);

    /**
     * 获取条目关联列表
     *
     * @param type 条目类型筛选，2=动画，可为空
     */
    SubjectRelationsDto getSubjectRelations(int subjectId, int limit, int offset, Integer type);

    /**
     * 获取章节评论列表
     */
    List<EpisodeCommentDto> getEpisodeComments(long episodeId);

    /**
     * 获取用户资料
     *
     * @param username Bangumi 用户名
     */
    UserProfileDto getUser(String username);

    /**
     * 获取用户条目收藏
     *
     * @param username    Bangumi 用户名或用户 ID
     * @param subjectType 条目大类，2=动画
     * @param type        收藏状态（在看/看过等）
     * @param limit       每页条数
     * @param offset      偏移量
     */
    UserCollectionsDto getUserCollections(String username, int subjectType, int type, int limit, int offset);

    /**
     * 获取当前用户的条目收藏
     */
    UserCollectionsDto getMeCollections(@NonNull String accessToken, @NonNull Integer subjectType, int type, int limit, int offset);

    /**
     * 更新当前用户对条目的收藏。
     */
    void updateCollection(@NonNull String accessToken, @NonNull Integer subjectId, UpdateCollectionBody body);
}
