/**
 * @author Ligg
 * @date 2026/5/9 18:27
 */
package com.ligg.api.dandanplayapi;

import com.ligg.api.config.WebClientConfig;
import com.ligg.common.apipath.DandanPlayApiPath;
import com.ligg.common.vo.dandanplay.DandanplayBangumiDetailVo;
import com.ligg.common.vo.dandanplay.DandanplayCommentVo;
import com.ligg.common.vo.dandanplay.DandanplayEpisodeVo;
import com.ligg.common.vo.dandanplay.DandanplaySearchEpisodesVo;
import com.ligg.common.vo.dandanplay.DandanplaySearchVo;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeoutException;

@Slf4j
@Validated
@Service
@NullMarked
@SuppressWarnings("SpellCheckingInspection")
public class DandanplayClientImpl implements DandanplayClient {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);

    private final WebClient dandanPlayClient;

    public DandanplayClientImpl(
            @Qualifier(WebClientConfig.DANDANPLAY_WEB_CLIENT) WebClient webClient) {
        dandanPlayClient = webClient;
    }

    @Override
    public @Nullable DandanplayCommentVo getDanmaku(int episodeId, @Nullable Boolean withRelated, int chConvert) {
        return dandanPlayClient.get()
                .uri(uriBuilder -> {
                    var b = uriBuilder.path(DandanPlayApiPath.DANDAN_API_COMMENT + episodeId)
                            .queryParam("chConvert", chConvert)
                            .queryParam("from", 0);
                    if (withRelated != null) {
                        b = b.queryParam("withRelated", withRelated);
                    }
                    return b.build();
                })
                .retrieve()
                .bodyToMono(DandanplayCommentVo.class)
                .timeout(REQUEST_TIMEOUT)
                .onErrorResume(TimeoutException.class, _ -> {
                    // 只对下载超时降级。
                    log.warn("弹弹play弹幕下载超时，返回空的远程弹幕: episodeId={}, timeout={}s",
                            episodeId, REQUEST_TIMEOUT.toSeconds());
                    return Mono.just(new DandanplayCommentVo(0, List.of()));
                })
                .block();
    }

    @Override
    public @Nullable DandanplaySearchVo searchAnimes(String keyword, @Nullable Integer type) {
        return dandanPlayClient.get()
                .uri(uriBuilder -> {
                    var b = uriBuilder.path(DandanPlayApiPath.DANDAN_API_SEARCH_ANIME)
                            .queryParam("keyword", keyword);
                    if (type != null) {
                        b = b.queryParam("type", type);
                    }
                    return b.build();
                })
                .retrieve()
                .bodyToMono(DandanplaySearchVo.class)
                .block(REQUEST_TIMEOUT);
    }

    @Override
    public @Nullable DandanplaySearchEpisodesVo searchEpisodes(String anime, @Nullable Boolean v2) {
        return dandanPlayClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path(DandanPlayApiPath.DANDAN_API_SEARCH_EPISODES)
                        .queryParam("anime", anime)
                        .queryParam("v2", v2 == null || v2)
                        .build())
                .retrieve()
                .bodyToMono(DandanplaySearchEpisodesVo.class)
                .block(REQUEST_TIMEOUT);
    }

    @Override
    public @Nullable DandanplayBangumiDetailVo getBangumiDetail(int bangumiId) {
        return dandanPlayClient.get()
                .uri(uriBuilder -> uriBuilder.path(DandanPlayApiPath.DANDAN_API_ELEMENT + '/' + bangumiId).build())
                .retrieve()
                .bodyToMono(DandanplayBangumiDetailVo.class)
                .block(REQUEST_TIMEOUT);
    }

    @Override
    public @Nullable DandanplayEpisodeVo getBangumiDetailByBangumiId(int bangumiId) {
        return dandanPlayClient.get()
                .uri(uriBuilder -> uriBuilder.path(DandanPlayApiPath.DANDAN_API_ELEMENT_BY_BANGUMI_ID + '/' + bangumiId).build())
                .retrieve()
                .bodyToMono(DandanplayEpisodeVo.class)
                .block(REQUEST_TIMEOUT);
    }
}
