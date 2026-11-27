package com.ligg.flowclient.service.impl;

import com.ligg.common.model.ImageFour;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto.Cast;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto.Character;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto.Item;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto.Person;
import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto;
import com.ligg.common.thirdparty.bangumi.response.SubjectStaffPersonsDto.Position;
import com.ligg.common.thirdparty.bangumi.response.SubjectStaffPersonsDto.PositionType;
import com.ligg.common.thirdparty.bangumi.response.SubjectStaffPersonsDto.Staff;
import com.ligg.common.thirdparty.bangumi.response.SubjectStaffPersonsDto;
import com.ligg.common.utils.InfoboxParser;
import com.ligg.common.vo.bangumi.SubjectCharactersVo;
import com.ligg.common.vo.bangumi.SubjectStaffPersonsVo;
import com.ligg.flowclient.mapper.BangumiSubjectPeopleMapper;
import com.ligg.flowclient.service.BangumiSubjectPeopleService;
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
public class BangumiSubjectPeopleServiceImpl implements BangumiSubjectPeopleService {

    private static final List<String> INFO_FIELDS = List.of("性别", "生日", "血型", "身高", "体重");

    private final BangumiSubjectPeopleMapper mapper;
    private final ObjectMapper objectMapper;

    @Override
    public SubjectCharactersVo getCharacters(int subjectId, int limit, int offset, Integer type,
                                   Supplier<SubjectCharactersDto> remote) {
        SubjectCharactersDto dto = limit > 0 && offset >= 0 ? loadLocal(subjectId, limit, offset, type) : null;
        if (dto == null) {
            dto = remote.get();
            saveRemoteFlags(dto);
        } else if (dto.getData().stream().anyMatch(BangumiSubjectPeopleServiceImpl::needsCharacterBackfill)) {
            backfillCharacters(subjectId, dto.getData(), remote);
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

    private void backfillCharacters(int subjectId, List<Item> items, Supplier<SubjectCharactersDto> remote) {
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

    private static boolean needsCharacterBackfill(Item item) {
        Character character = item.getCharacter();
        return character.getLock() == null || character.getNsfw() == null || !hasCover(character.getImages())
                || people(item).stream().anyMatch(person ->
                        person.getLock() == null || person.getNsfw() == null || !hasCover(person.getImages()));
    }

    private static boolean hasCover(ImageFour images) {
        return images != null && (StringUtils.hasText(images.getLarge()) || StringUtils.hasText(images.getMedium())
                || StringUtils.hasText(images.getSmall()) || StringUtils.hasText(images.getGrid()));
    }

    @Override
    public SubjectStaffPersonsVo getStaffPersons(int subjectId, int limit, int offset, Supplier<SubjectStaffPersonsDto> remote) {
        Integer total = limit > 0 && offset >= 0 ? mapper.countPeople(subjectId) : null;
        SubjectStaffPersonsVo result = new SubjectStaffPersonsVo();
        if (total == null) {
            SubjectStaffPersonsDto upstream = remote.get();
            result.setTotal(upstream.getTotal());
            result.setData(upstream.getData());
        } else {
            List<SubjectStaffPersonsDto.Item> items = offset < total ? loadPage(subjectId, limit, offset) : List.of();
            if (claimStaffBackfill(subjectId, items)) {
                backfillStaff(subjectId, items, remote);
            }
            result.setTotal(total);
            result.setData(items);
        }

        if (result.getData() != null) {
            for (SubjectStaffPersonsDto.Item item : result.getData()) {
                if (item == null) {
                    continue;
                }
                Staff staff = item.getStaff();
                if (staff != null) {
                    staff.setLock(Boolean.TRUE.equals(staff.getLock()));
                    staff.setNsfw(Boolean.TRUE.equals(staff.getNsfw()));
                }
                if (item.getPositions() != null) {
                    item.getPositions().stream().filter(Objects::nonNull)
                            .forEach(BangumiSubjectPeopleServiceImpl::normalizePositionText);
                }
            }
        }
        return result;
    }

    private static void normalizePositionText(Position position) {
        position.setSummary(Objects.requireNonNullElse(position.getSummary(), ""));
        position.setAppearEps(Objects.requireNonNullElse(position.getAppearEps(), ""));
        PositionType type = position.getType();
        if (type != null) {
            type.setCn(Objects.requireNonNullElse(type.getCn(), ""));
            type.setEn(Objects.requireNonNullElse(type.getEn(), ""));
            type.setJp(Objects.requireNonNullElse(type.getJp(), ""));
        }
    }

    private List<SubjectStaffPersonsDto.Item> loadPage(int subjectId, int limit, int offset) {
        var rows = mapper.selectPeople(subjectId, limit, offset);
        if (rows.isEmpty()) {
            return List.of();
        }

        Map<Integer, List<Position>> positions = new HashMap<>();
        var ids = rows.stream().map(BangumiSubjectPeopleMapper.StaffRow::id).toList();
        for (var row : mapper.selectPositions(subjectId, ids)) {
            Position position;
            if (row.positionDetails() == null) {
                var type = new PositionType();
                type.setId(row.position());
                position = new Position();
                position.setType(type);
            } else {
                position = objectMapper.readValue(row.positionDetails(), Position.class);
            }
            position.setAppearEps(row.appearEps());
            positions.computeIfAbsent(row.personId(), ignored -> new ArrayList<>()).add(position);
        }

        return rows.stream().map(row -> {
            var infobox = InfoboxParser.toMap(row.infobox());
            Staff staff = new Staff();
            staff.setId(row.id());
            staff.setName(row.name());
            staff.setNameCN(infobox.get("简体中文名"));
            staff.setType(row.type());
            staff.setInfo(InfoboxParser.toInfo(infobox, INFO_FIELDS, (key, value) -> key + " " + value));
            staff.setCareer(row.career() == null ? List.of()
                    : objectMapper.readValue(row.career(), new TypeReference<>() {}));
            staff.setComment(row.comments());
            staff.setLock(row.locked());
            staff.setNsfw(row.nsfw());
            staff.setImages(readCover(row.cover()));

            SubjectStaffPersonsDto.Item item = new SubjectStaffPersonsDto.Item();
            item.setStaff(staff);
            item.setPositions(positions.getOrDefault(row.id(), List.of()));
            return item;
        }).toList();
    }

    private void backfillStaff(int subjectId, List<SubjectStaffPersonsDto.Item> items, Supplier<SubjectStaffPersonsDto> remote) {
        SubjectStaffPersonsDto upstream;
        try {
            upstream = remote.get();
        } catch (RuntimeException e) {
            log.warn("获取 Bangumi 制作人员回填数据失败，subjectId={}", subjectId, e);
            return;
        }
        if (upstream == null || upstream.getData() == null) {
            return;
        }

        Map<Integer, SubjectStaffPersonsDto.Item> remotePeople = new HashMap<>();
        for (SubjectStaffPersonsDto.Item item : upstream.getData()) {
            if (item != null && item.getStaff() != null) {
                remotePeople.put(item.getStaff().getId(), item);
            }
        }

        for (SubjectStaffPersonsDto.Item item : items) {
            SubjectStaffPersonsDto.Item match = remotePeople.get(item.getStaff().getId());
            if (match != null) {
                backfillPerson(item.getStaff(), match.getStaff());
                backfillPositions(subjectId, item, match.getPositions());
            }
        }
    }

    private void backfillPerson(Staff staff, Staff remote) {
        Boolean locked = staff.getLock() == null ? remote.getLock() : null;
        Boolean nsfw = staff.getNsfw() == null ? remote.getNsfw() : null;
        ImageFour images = staff.getImages() == null ? remote.getImages() : null;
        if (locked != null) {
            staff.setLock(locked);
        }
        if (nsfw != null) {
            staff.setNsfw(nsfw);
        }
        if (images != null) {
            staff.setImages(images);
        }

        try {
            if (locked != null || nsfw != null) {
                mapper.fillPersonFlags(staff.getId(), locked, nsfw);
            }
            if (images != null) {
                saveCover(mapper::fillPersonCover, staff.getId(), images);
            }
        } catch (DataAccessException e) {
            log.warn("保存 Bangumi 制作人员资料失败，personId={}", staff.getId(), e);
        }
    }

    private void backfillPositions(int subjectId, SubjectStaffPersonsDto.Item item, List<Position> remotePositions) {
        if (remotePositions == null) {
            return;
        }
        Map<Integer, Position> byId = new HashMap<>();
        for (Position position : remotePositions) {
            if (position != null && position.getType() != null) {
                byId.put(position.getType().getId(), position);
            }
        }
        for (Position position : item.getPositions()) {
            Position upstream = byId.get(position.getType().getId());
            if (position.getSummary() != null || upstream == null) {
                continue;
            }
            Position details = new Position();
            details.setType(upstream.getType());
            details.setSummary(upstream.getSummary() == null ? "" : upstream.getSummary());
            position.setType(details.getType());
            position.setSummary(details.getSummary());

            int personId = item.getStaff().getId();
            try {
                mapper.fillPositionDetails(subjectId, personId, details.getType().getId(),
                        objectMapper.writeValueAsString(details));
            } catch (DataAccessException | JacksonException e) {
                log.warn("保存 Bangumi 制作职位失败，subjectId={}, personId={}", subjectId, personId, e);
            }
        }
    }

    private boolean claimStaffBackfill(int subjectId, List<SubjectStaffPersonsDto.Item> items) {
        List<Integer> people = new ArrayList<>();
        List<Integer> peopleWithMissingPositions = new ArrayList<>();
        for (SubjectStaffPersonsDto.Item item : items) {
            Staff staff = item.getStaff();
            if (staff.getImages() == null || staff.getLock() == null || staff.getNsfw() == null) {
                people.add(staff.getId());
            }
            if (item.getPositions().stream().anyMatch(position -> position.getSummary() == null)) {
                peopleWithMissingPositions.add(staff.getId());
            }
        }
        int claimed = people.isEmpty() ? 0 : mapper.claimStaffPersonBackfill(people);
        if (!peopleWithMissingPositions.isEmpty()) {
            claimed += mapper.claimStaffPositionBackfill(subjectId, peopleWithMissingPositions);
        }
        return claimed > 0;
    }
}
