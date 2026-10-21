/**
 * @author Ligg
 * @date 2026/5/9 18:27
 */
package com.ligg.api.dandanplayapi;

import com.ligg.common.vo.dandanplay.DandanplayBangumiDetailVo;
import com.ligg.common.vo.dandanplay.DandanplayEpisodeVo;
import com.ligg.common.vo.dandanplay.DandanplaySearchEpisodesVo;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.validation.annotation.Validated;

import com.ligg.common.vo.dandanplay.DandanplayCommentVo;
import com.ligg.common.vo.dandanplay.DandanplaySearchVo;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

@Validated
@NullMarked
public interface DandanplayClient {

    /**
     * 获取弹弹play弹幕
     *
     * @param episodeId   弹幕库编号
     * @param withRelated 是否同时获取关联的第三方弹幕
     * @param chConvert   是否转换为中文
     * @return 弹幕列表
     */
    @Nullable DandanplayCommentVo getDanmaku(int episodeId, @Nullable Boolean withRelated, int chConvert);

    /**
     * 弹弹play搜索番剧
     */
    @Nullable DandanplaySearchVo searchAnimes(@NotNull @Size(min = 2, message = "keyword 长度不能小于 2") String keyword,
                                            @Nullable Integer type);

    /**
     * 调用弹弹play新版剧集搜索接口。
     *
     * @param anime 动漫搜索关键词
     * @param v2    是否启用新版搜索引擎
     */
    @Nullable DandanplaySearchEpisodesVo searchEpisodes(@NotNull @Size(min = 2, message = "anime 长度不能小于 2") String anime,
                                                      @Nullable Boolean v2);

    /**
     * 获取番剧元素
     */
    @Nullable DandanplayBangumiDetailVo getBangumiDetail(int bangumiId);

    /**
     * 获取番剧元素(根据bangumiId)
     */
    @Nullable DandanplayEpisodeVo getBangumiDetailByBangumiId(int bangumiId);
}
