package com.ligg.flowclient.service;

import com.ligg.common.thirdparty.bangumi.response.SubjectCharactersDto;
import com.ligg.common.thirdparty.bangumi.response.SubjectStaffPersonsDto;
import com.ligg.common.vo.bangumi.SubjectCharactersVo;
import com.ligg.common.vo.bangumi.SubjectStaffPersonsVo;

import java.util.function.Supplier;

public interface BangumiSubjectPeopleService {

    SubjectCharactersVo getCharacters(int subjectId, int limit, int offset, Integer type,
                                     Supplier<SubjectCharactersDto> remote);

    SubjectStaffPersonsVo getStaffPersons(int subjectId, int limit, int offset,
                                         Supplier<SubjectStaffPersonsDto> remote);
}
