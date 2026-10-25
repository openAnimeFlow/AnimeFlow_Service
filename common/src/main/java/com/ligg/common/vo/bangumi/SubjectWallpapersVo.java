package com.ligg.common.vo.bangumi;

import lombok.Data;

import java.util.List;

/** 单个番剧的壁纸、Logo 和海报。 */
@Data
public class SubjectWallpapersVo {
    private Integer subjectId;
    private String name;
    private String nameCn;
    private Integer rank;
    private String date;
    private List<String> backdrops;
    private List<String> logos;
    private List<String> posters;
}
