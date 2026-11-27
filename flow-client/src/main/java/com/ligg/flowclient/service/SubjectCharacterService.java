package com.ligg.flowclient.service;

import com.ligg.common.model.ImageFour;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto.Cast;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto.Character;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto.Item;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto.Person;
import com.ligg.common.utils.InfoboxParser;
import com.ligg.common.vo.bangumi.SubjectCharactersVo;
import com.ligg.flowclient.mapper.BangumiSubjectCharacterMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

@Slf4j
@Service
@RequiredArgsConstructor
public class SubjectCharacterService {

    private static final List<String> INFO_FIELDS = List.of("性别", "生日", "血型", "身高", "体重");

    private final BangumiSubjectCharacterMapper mapper;
    private final ObjectMapper objectMapper;

    public SubjectCharactersVo get(int subjectId, int limit, int offset, Integer type,
                                   Supplier<SubjectCharactersDto> remote) {
        SubjectCharactersDto dto = limit > 0 && offset >= 0 ? loadLocal(subjectId, limit, offset, type) : null;
        if (dto == null) {
            dto = remote.get();
            saveRemoteFlags(dto);
        } else if (dto.getData().stream().anyMatch(SubjectCharacterService::needsBackfill)) {
            backfill(subjectId, dto.getData(), remote);
        }

        if (dto.getData() != null) {
            for (Item item : dto.getData()) {
                if (item == null) {
                    continue;
                }
                Character character = item.getCharacter();
                if (character != null) {
                    character.setLock(Boolean.TRUE.equals(character.getLock()));
                    character.setNsfw(Boolean.TRUE.equals(character.getNsfw()));
                }
                for (Person person : people(item)) {
                    person.setLock(Boolean.TRUE.equals(person.getLock()));
                    person.setNsfw(Boolean.TRUE.equals(person.getNsfw()));
                }
            }
        }

        SubjectCharactersVo result = new SubjectCharactersVo();
        result.setTotal(dto.getTotal());
        result.setData(dto.getData());
        return result;
    }

    private SubjectCharactersDto loadLocal(int subjectId, int limit, int offset, Integer type) {
        // Sensitive subjects retain Bangumi's authorization and visibility handling.
        Integer total = mapper.countCharacters(subjectId, type);
        if (total == null) {
            return null;
        }

        List<Item> items = new ArrayList<>();
        if (total > offset) {
            for (var row : mapper.selectCharacters(subjectId, type, limit, offset)) {
                if (row.name() == null) {
                    return null;
                }
                Character character = new Character();
                character.setId(row.characterId());
                character.setName(row.name());
                Map<String, String> infobox = InfoboxParser.toMap(row.infobox());
                character.setNameCN(infobox.get("简体中文名"));
                character.setInfo(InfoboxParser.toInfo(infobox, INFO_FIELDS, (key, value) -> key + " " + value));
                character.setRole(row.role());
                character.setComment(row.comments());
                character.setSummary(row.summary());
                character.setLock(row.locked());
                character.setNsfw(row.nsfw());
                character.setImages(readCover(row.cover()));

                Item item = new Item();
                item.setCharacter(character);
                item.setType(row.type());
                item.setOrder(row.sortOrder());
                items.add(item);
            }
        }

        if (!items.isEmpty()) {
            List<Integer> ids = items.stream().map(item -> item.getCharacter().getId()).distinct().toList();
            Map<Integer, List<Cast>> casts = new HashMap<>();
            for (var row : mapper.selectCasts(subjectId, ids)) {
                if (row.name() == null) {
                    return null;
                }
                Person person = new Person();
                person.setId(row.personId());
                person.setName(row.name());
                Map<String, String> infobox = InfoboxParser.toMap(row.infobox());
                person.setNameCN(infobox.get("简体中文名"));
                person.setInfo(InfoboxParser.toInfo(infobox, INFO_FIELDS, (key, value) -> key + " " + value));
                person.setType(row.type());
                person.setComment(row.comments());
                person.setSummary(row.summary());
                person.setLock(row.locked());
                person.setNsfw(row.nsfw());
                person.setCareer(row.career() == null ? List.of()
                        : objectMapper.readValue(row.career(), new TypeReference<>() {}));
                person.setImages(readCover(row.cover()));

                Cast cast = new Cast();
                cast.setPerson(person);
                cast.setRelation(row.relation());
                cast.setSummary(row.relationSummary());
                casts.computeIfAbsent(row.characterId(), ignored -> new ArrayList<>()).add(cast);
            }
            items.forEach(item -> item.setCasts(casts.getOrDefault(item.getCharacter().getId(), List.of())));
        }

        SubjectCharactersDto dto = new SubjectCharactersDto();
        dto.setData(items);
        dto.setTotal(total);
        return dto;
    }

    private void backfill(int subjectId, List<Item> items, Supplier<SubjectCharactersDto> remote) {
        SubjectCharactersDto dto;
        try {
            dto = remote.get();
        } catch (RuntimeException e) {
            log.warn("获取 Bangumi 角色和声优封面失败，subjectId={}", subjectId, e);
            return;
        }
        if (dto == null || dto.getData() == null) {
            return;
        }

        saveRemoteFlags(dto);
        Map<Integer, Character> characters = new HashMap<>();
        Map<Integer, Person> remotePeople = new HashMap<>();
        for (Item item : dto.getData()) {
            if (item == null) {
                continue;
            }
            Character character = item.getCharacter();
            if (character != null) {
                characters.put(character.getId(), character);
            }
            for (Person person : people(item)) {
                remotePeople.put(person.getId(), person);
            }
        }

        for (Item item : items) {
            Character character = item.getCharacter();
            Character upstream = characters.get(character.getId());
            if (upstream != null) {
                if (character.getLock() == null) {
                    character.setLock(upstream.getLock());
                }
                if (character.getNsfw() == null) {
                    character.setNsfw(upstream.getNsfw());
                }
                if (!hasCover(character.getImages()) && hasCover(upstream.getImages())) {
                    saveCover(mapper::fillCharacterCover, character.getId(), upstream.getImages());
                    character.setImages(upstream.getImages());
                }
            }
            for (Person person : people(item)) {
                Person upstreamPerson = remotePeople.get(person.getId());
                if (upstreamPerson == null) {
                    continue;
                }
                if (person.getLock() == null) {
                    person.setLock(upstreamPerson.getLock());
                }
                if (person.getNsfw() == null) {
                    person.setNsfw(upstreamPerson.getNsfw());
                }
                if (!hasCover(person.getImages()) && hasCover(upstreamPerson.getImages())) {
                    saveCover(mapper::fillPersonCover, person.getId(), upstreamPerson.getImages());
                    person.setImages(upstreamPerson.getImages());
                }
            }
        }
    }

    private void saveRemoteFlags(SubjectCharactersDto dto) {
        if (dto.getData() == null) {
            return;
        }
        Set<Integer> savedCharacters = new HashSet<>();
        Set<Integer> savedPeople = new HashSet<>();
        for (Item item : dto.getData()) {
            if (item == null) {
                continue;
            }
            try {
                Character character = item.getCharacter();
                if (character != null && character.getId() != null
                        && (character.getLock() != null || character.getNsfw() != null)
                        && savedCharacters.add(character.getId())) {
                    mapper.fillCharacterFlags(character.getId(), character.getLock(), character.getNsfw());
                }
                for (Person person : people(item)) {
                    if (person.getId() != null && (person.getLock() != null || person.getNsfw() != null)
                            && savedPeople.add(person.getId())) {
                        mapper.fillPersonFlags(person.getId(), person.getLock(), person.getNsfw());
                    }
                }
            } catch (DataAccessException e) {
                log.warn("Failed to persist Bangumi character or cast flags", e);
            }
        }
    }

    private static List<Person> people(Item item) {
        return item.getCasts() == null ? List.of() : item.getCasts().stream()
                .filter(Objects::nonNull).map(Cast::getPerson).filter(Objects::nonNull).toList();
    }

    private void saveCover(BiConsumer<Integer, String> update, int id, ImageFour cover) {
        try {
            update.accept(id, objectMapper.writeValueAsString(cover));
        } catch (DataAccessException | JacksonException e) {
            log.warn("保存 Bangumi 封面失败，id={}", id, e);
        }
    }

    private ImageFour readCover(String json) {
        return json == null ? null : objectMapper.readValue(json, ImageFour.class);
    }

    private static boolean needsBackfill(Item item) {
        Character character = item.getCharacter();
        return character.getLock() == null || character.getNsfw() == null || !hasCover(character.getImages())
                || people(item).stream().anyMatch(person ->
                        person.getLock() == null || person.getNsfw() == null || !hasCover(person.getImages()));
    }

    private static boolean hasCover(ImageFour images) {
        return images != null && (StringUtils.hasText(images.getLarge()) || StringUtils.hasText(images.getMedium())
                || StringUtils.hasText(images.getSmall()) || StringUtils.hasText(images.getGrid()));
    }
}
