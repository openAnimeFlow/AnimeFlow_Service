package com.ligg.flowclient.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ligg.api.dandanplayapi.DandanplayClient;
import com.ligg.common.entity.BangumiEpisodeEntity;
import com.ligg.common.vo.dandanplay.DandanplayDetailVo;
import com.ligg.common.vo.dandanplay.DandanplayEpisodeVo;
import com.ligg.common.vo.dandanplay.DandanplayCommentVo;
import com.ligg.flowclient.mapper.BangumiEpisodeMapper;
import com.ligg.flowclient.mapper.DanmakuMapper;
import com.ligg.common.entity.DanmakuEntity;
import com.ligg.flowclient.module.dto.DanmakuDto;
import com.ligg.flowclient.service.DanmakuService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;

@Service
@RequiredArgsConstructor
@Slf4j
public class DanmakuServiceImpl extends ServiceImpl<DanmakuMapper, DanmakuEntity> implements DanmakuService {

    private final DanmakuMapper danmakuMapper;
    private final BangumiEpisodeMapper episodeMapper;
    private final DandanplayClient dandanplayClient;

    @Override
    public @NonNull DandanplayCommentVo getDandanplayDanmaku(int subjectId, int episodeId,
                                                            @NonNull Boolean withRelated, int chConvert) {
        List<BangumiEpisodeEntity> localEpisodes = episodeMapper.selectMainEpisodes(subjectId);
        BangumiEpisodeEntity target = localEpisodes.stream()
                .filter(episode -> Integer.valueOf(episodeId).equals(episode.getId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("剧集不存在、不属于当前条目或不是正片"));
        Integer episodeNumber = target.getSort();
        if (episodeNumber == null || episodeNumber <= 0) {
            throw new IllegalArgumentException("正片集号无效");
        }
        DandanplayEpisodeVo detail = dandanplayClient.getBangumiDetailByBangumiId(subjectId);
        if (detail == null || !detail.success() || detail.bangumi() == null
                || detail.bangumi().episodes() == null) {
            return new DandanplayCommentVo(0, List.of());
        }
        TreeMap<Integer, Set<Integer>> remoteEpisodes = indexMainEpisodes(detail.bangumi().episodes());
        List<Integer> localNumbers = localEpisodes.stream().map(BangumiEpisodeEntity::getSort).toList();
        Integer remoteEpisodeId = resolveEpisodeId(localNumbers, episodeNumber, remoteEpisodes);
        if (remoteEpisodeId == null) {
            log.info("无法唯一匹配弹弹play正片, subjectId={}, episodeId={}, sort={}, localNumbers={}, remoteNumbers={}, candidates={}",
                    subjectId, episodeId, episodeNumber, localNumbers, remoteEpisodes.keySet(),
                    remoteEpisodes.getOrDefault(episodeNumber, Set.of()));
            return new DandanplayCommentVo(0, List.of());
        }
        DandanplayCommentVo result = dandanplayClient.getDanmaku(remoteEpisodeId, withRelated, chConvert);
        return result != null ? result : new DandanplayCommentVo(0, List.of());
    }

    private static TreeMap<Integer, Set<Integer>> indexMainEpisodes(List<DandanplayDetailVo.EpisodeVo> episodes) {
        TreeMap<Integer, Set<Integer>> result = new TreeMap<>();
        for (var episode : episodes) {
            if (episode == null || episode.episodeId() <= 0 || episode.episodeNumber() == null) continue;
            try {
                int number = new BigDecimal(episode.episodeNumber().trim()).intValueExact();
                if (number > 0) {
                    result.computeIfAbsent(number, ignored -> new HashSet<>()).add(episode.episodeId());
                }
            } catch (NumberFormatException | ArithmeticException e) {
                // SP、OP、预告及小数集号不参与整数正片匹配；1.0 等写法仍可识别。
            }
        }
        return result;
    }

    private static @Nullable Integer resolveEpisodeId(List<Integer> localNumbers, int number,
                                                       TreeMap<Integer, Set<Integer>> remoteEpisodes) {
        if (localNumbers.stream().filter(n -> Integer.valueOf(number).equals(n)).count() != 1) return null;
        List<Integer> remoteNumbers = new ArrayList<>(remoteEpisodes.keySet());
        // 两边集数相同、编号连续且一方从 1 开始，才允许将分段内编号映射为累计编号。
        // 先判断整段映射，避免 1..14 对 13..26 时把本地第 13 集误匹配到远端第 13 话。
        boolean alignedSegment = localNumbers.size() > 1 && localNumbers.size() == remoteNumbers.size()
                && isConsecutive(localNumbers) && isConsecutive(remoteNumbers)
                && (localNumbers.getFirst() == 1 || remoteNumbers.getFirst() == 1)
                && remoteEpisodes.values().stream().allMatch(ids -> ids.size() == 1)
                && remoteEpisodes.values().stream().flatMap(Set::stream).distinct().count() == remoteNumbers.size();
        int remoteNumber = alignedSegment ? remoteNumbers.get(localNumbers.indexOf(number)) : number;
        Set<Integer> matches = remoteEpisodes.getOrDefault(remoteNumber, Set.of());
        return matches.size() == 1 ? matches.iterator().next() : null;
    }

    private static boolean isConsecutive(List<Integer> numbers) {
        if (numbers.isEmpty() || numbers.getFirst() == null || numbers.getFirst() <= 0) return false;
        for (int i = 1; i < numbers.size(); i++) {
            if (numbers.get(i) == null || (long) numbers.get(i) != (long) numbers.get(i - 1) + 1) return false;
        }
        return true;
    }

    @Override
    public @NonNull DandanplayCommentVo getDanmaku(int episodeId, Boolean withRelated, int chConvert) {
        DandanplayCommentVo upstream = dandanplayClient.getDanmaku(episodeId, withRelated, chConvert);
        List<DandanplayCommentVo.DanmakuVo> merged = new ArrayList<>(
                upstream != null && upstream.comments() != null ? upstream.comments() : List.of());
        return new DandanplayCommentVo(merged.size(), merged);
    }

    @Override
    public void saveLocalDanmaku(DanmakuDto dto, long userId) {
        BangumiEpisodeEntity episode = episodeMapper.selectById(dto.getEpisodeId());
        if (episode == null || !dto.getSubjectId().equals(episode.getSubjectId())) {
            throw new IllegalArgumentException("剧集不存在或不属于当前条目");
        }
        DanmakuEntity entity = new DanmakuEntity();
        BeanUtils.copyProperties(dto, entity);
        entity.setUserId(userId);
        entity.setSource("[AnimeFlow]");
        entity.setCreateTime(LocalDateTime.now());
        danmakuMapper.insert(entity);
    }

    @Override
    public @NonNull List<DandanplayCommentVo.DanmakuVo> getLocalDanmaku(int subjectId, int episodeId) {
        return danmakuMapper.selectList(new LambdaQueryWrapper<DanmakuEntity>()
                        .eq(DanmakuEntity::getEpisodeId, episodeId)
                        .eq(DanmakuEntity::getSubjectId, subjectId))
                .stream()
                .map(DanmakuServiceImpl::toAnimeFlowItem)
                .toList();
    }

    private static DandanplayCommentVo.DanmakuVo toAnimeFlowItem(DanmakuEntity e) {
        return new DandanplayCommentVo.DanmakuVo(
                e.getId(),
                buildP(e),
                e.getComment() != null ? e.getComment() : ""
        );
    }

    /**
     * 与弹弹前四段一致：「时间(秒),类型,颜色(十进制),平台」；本站额外追加第五段 Flow {@code userId}（无则 0）。平台取 {@link DanmakuEntity#getSource()}，逗号转空格。
     */
    private static String buildP(DanmakuEntity e) {
        double timeSec = e.getTime() != null ? e.getTime() : 0.0;
        int type = e.getType() != null ? e.getType() : 1;
        int color = e.getColor() != null ? e.getColor() : 0xFFFFFF;
        String platform = (e.getSource() != null && !e.getSource().isBlank())
                ? e.getSource().replace(",", " ")
                : "AnimeFlow";
        long userId = e.getUserId() != null ? e.getUserId() : 0L;
        return String.format(Locale.ROOT, "%.3f,%d,%d,%s,%d", timeSec, type, color, platform, userId);
    }
}
