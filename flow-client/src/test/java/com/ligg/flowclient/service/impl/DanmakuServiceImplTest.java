package com.ligg.flowclient.service.impl;

import com.ligg.api.dandanplayapi.DandanplayClient;
import com.ligg.common.entity.BangumiEpisodeEntity;
import com.ligg.common.vo.dandanplay.DandanplayCommentVo;
import com.ligg.common.vo.dandanplay.DandanplayDetailVo;
import com.ligg.common.vo.dandanplay.DandanplayEpisodeVo;
import com.ligg.flowclient.mapper.BangumiEpisodeMapper;
import com.ligg.flowclient.mapper.DanmakuMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DanmakuServiceImplTest {
    private static final int SUBJECT_ID = 395782;
    private static final int LOCAL_ID = 1000;
    private static final int REMOTE_ID = 176640001;

    @Mock private DanmakuMapper danmakuMapper;
    @Mock private BangumiEpisodeMapper episodeMapper;
    @Mock private DandanplayClient dandanplayClient;
    @InjectMocks private DanmakuServiceImpl service;

    @ParameterizedTest(name = "{0}")
    @MethodSource("matchingCases")
    void downloadsMatchingEpisode(String description, List<Integer> localNumbers,
                                  List<DandanplayDetailVo.EpisodeVo> remoteEpisodes,
                                  int localIndex, int expectedRemoteId) {
        stubLocal(localNumbers);
        stubRemote(remoteEpisodes);
        DandanplayCommentVo expected = new DandanplayCommentVo(1,
                List.of(new DandanplayCommentVo.DanmakuVo(1L, "0,1,16777215,test", "test")));
        when(dandanplayClient.getDanmaku(expectedRemoteId, true, 2)).thenReturn(expected);

        assertSame(expected, service.getDandanplayDanmaku(SUBJECT_ID, LOCAL_ID + localIndex, true, 2));
        verify(dandanplayClient).getDanmaku(expectedRemoteId, true, 2);
    }

    static Stream<Arguments> matchingCases() {
        var jojo = new ArrayList<>(remoteRange(25, 14));
        jojo.add(remote(176649101, "C1"));
        jojo.add(remote(176649102, "C2"));
        jojo.add(remote(176649103, "C3"));
        jojo.add(remote(176649104, "C4"));
        Collections.reverse(jojo);
        return Stream.of(
                Arguments.of("原始编号25直接匹配", range(25, 14), jojo, 0, REMOTE_ID),
                Arguments.of("Part.3局部编号第一集", range(1, 14), jojo, 0, REMOTE_ID),
                Arguments.of("Part.3局部编号最后一集", range(1, 14), jojo, 13, REMOTE_ID + 13),
                Arguments.of("远端从1开始的反向映射", range(25, 14), remoteRange(1, 14), 13, REMOTE_ID + 13),
                Arguments.of("重叠编号按整段对应", range(1, 14), remoteRange(13, 14), 12, REMOTE_ID + 12),
                Arguments.of("本地缺集仍按真实编号匹配", List.of(25, 27), remoteRange(25, 14), 1, REMOTE_ID + 2),
                Arguments.of("两边缺集仍可精确匹配", List.of(25, 27),
                        List.of(remote(REMOTE_ID, "25"), remote(REMOTE_ID + 2, "27")), 1, REMOTE_ID + 2),
                Arguments.of("普通单集匹配", List.of(1), remoteRange(1, 1), 0, REMOTE_ID),
                Arguments.of("格式兼容且同ID去重", List.of(1),
                        Arrays.asList(remote(REMOTE_ID, " 01.0 "), remote(REMOTE_ID, "1"),
                                remote(2, "SP1"), remote(3, "1.5"), remote(4, null),
                                remote(0, "1"), remote(5, "2147483648"), null), 0, REMOTE_ID)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unmatchedCases")
    void doesNotDownloadAmbiguousOrMissingEpisodes(String description, List<Integer> localNumbers,
                                                   List<DandanplayDetailVo.EpisodeVo> remoteEpisodes) {
        stubLocal(localNumbers);
        stubRemote(remoteEpisodes);

        assertEquals(new DandanplayCommentVo(0, List.of()),
                service.getDandanplayDanmaku(SUBJECT_ID, LOCAL_ID, false, 0));
        verify(dandanplayClient, never()).getDanmaku(anyInt(), anyBoolean(), anyInt());
    }

    static Stream<Arguments> unmatchedCases() {
        return Stream.of(
                Arguments.of("集数不一致不做偏移", range(1, 13), remoteRange(25, 14)),
                Arguments.of("本地缺集中间编号不做偏移", List.of(1, 3), remoteRange(25, 2)),
                Arguments.of("远端缺集中间编号不做偏移", List.of(1, 2),
                        List.of(remote(REMOTE_ID, "25"), remote(REMOTE_ID + 2, "27"))),
                Arguments.of("同号不同ID不唯一", List.of(1, 2),
                        List.of(remote(REMOTE_ID, "1"), remote(REMOTE_ID + 1, "1.0"))),
                Arguments.of("远端重号不能按顺序兜底", List.of(1, 2),
                        List.of(remote(REMOTE_ID, "25"), remote(REMOTE_ID + 1, "25"), remote(REMOTE_ID + 2, "26"))),
                Arguments.of("同ID不同号不能按顺序兜底", List.of(1, 2),
                        List.of(remote(REMOTE_ID, "25"), remote(REMOTE_ID, "26"))),
                Arguments.of("本地重复编号不唯一", List.of(1, 1), remoteRange(1, 2)),
                Arguments.of("双方均非1开始不猜偏移", range(13, 2), remoteRange(25, 2)),
                Arguments.of("单集不能推断整段偏移", List.of(1), remoteRange(25, 1)),
                Arguments.of("没有正片", List.of(1), List.of(remote(1, "C1"), remote(2, "OP"))),
                Arguments.of("空剧集列表", List.of(1), List.of())
        );
    }

    @Test
    void rejectsEpisodeOutsideSubjectMainEpisodesBeforeCallingUpstream() {
        stubLocal(List.of(1));
        assertThrows(IllegalArgumentException.class,
                () -> service.getDandanplayDanmaku(SUBJECT_ID, LOCAL_ID + 1, false, 0));
        verifyNoInteractions(dandanplayClient);
    }

    @Test
    void rejectsInvalidLocalNumber() {
        stubLocal(Collections.singletonList(null));
        assertThrows(IllegalArgumentException.class,
                () -> service.getDandanplayDanmaku(SUBJECT_ID, LOCAL_ID, false, 0));
        verifyNoInteractions(dandanplayClient);
    }

    @ParameterizedTest
    @MethodSource("missingDetails")
    void returnsEmptyForMissingDetails(DandanplayEpisodeVo detail) {
        stubLocal(List.of(1));
        when(dandanplayClient.getBangumiDetailByBangumiId(SUBJECT_ID)).thenReturn(detail);
        assertEquals(new DandanplayCommentVo(0, List.of()),
                service.getDandanplayDanmaku(SUBJECT_ID, LOCAL_ID, false, 0));
        verify(dandanplayClient, never()).getDanmaku(anyInt(), anyBoolean(), anyInt());
    }

    static Stream<Arguments> missingDetails() {
        return Stream.of(Arguments.of((Object) null),
                Arguments.of(new DandanplayEpisodeVo(null, 0, true, null)),
                Arguments.of(new DandanplayEpisodeVo(null, 1, false, "failed")));
    }

    @Test
    void returnsEmptyWhenUpstreamCommentsAreNull() {
        stubLocal(List.of(1));
        stubRemote(remoteRange(1, 1));
        assertEquals(new DandanplayCommentVo(0, List.of()),
                service.getDandanplayDanmaku(SUBJECT_ID, LOCAL_ID, false, 0));
        verify(dandanplayClient).getDanmaku(REMOTE_ID, false, 0);
    }

    private void stubLocal(List<Integer> numbers) {
        List<BangumiEpisodeEntity> episodes = IntStream.range(0, numbers.size()).mapToObj(i -> {
            var episode = new BangumiEpisodeEntity();
            episode.setId(LOCAL_ID + i);
            episode.setSort(numbers.get(i));
            return episode;
        }).toList();
        when(episodeMapper.selectMainEpisodes(SUBJECT_ID)).thenReturn(episodes);
    }

    private void stubRemote(List<DandanplayDetailVo.EpisodeVo> episodes) {
        var detail = mock(DandanplayDetailVo.class);
        when(detail.episodes()).thenReturn(episodes);
        when(dandanplayClient.getBangumiDetailByBangumiId(SUBJECT_ID))
                .thenReturn(new DandanplayEpisodeVo(detail, 0, true, null));
    }

    private static List<Integer> range(int first, int count) {
        return IntStream.range(first, first + count).boxed().toList();
    }

    private static List<DandanplayDetailVo.EpisodeVo> remoteRange(int first, int count) {
        return IntStream.range(0, count).mapToObj(i -> remote(REMOTE_ID + i, String.valueOf(first + i))).toList();
    }

    private static DandanplayDetailVo.EpisodeVo remote(int id, String number) {
        return new DandanplayDetailVo.EpisodeVo(null, id, "第" + number + "话", number, null, null);
    }
}
