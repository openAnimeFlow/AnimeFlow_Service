package com.ligg.common.vo.dandanplay;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * 剧集搜索响应；与不包含剧集列表的番剧搜索响应分开建模。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DandanplaySearchEpisodesVo(
        List<Anime> animes,
        Boolean hasMore,
        int errorCode,
        boolean success,
        String errorMessage) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Anime(long animeId,
                        String animeTitle,
                        String type,
                        String typeDescription,
                        List<Episode> episodes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Episode(long episodeId, String episodeTitle) {
    }
}
