package com.ligg.common.vo.bangumi;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.util.List;

/** 单个番剧的壁纸、Logo 和海报。 */
@Data
public class WallpapersVo {
    private Integer subjectId;
    private String name;
    private String nameCn;
    private Integer rank;
    private String date;
    /** 当前用户是否收藏；匿名访问时不返回该字段 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Boolean favorite;
    private List<String> backdrops;
    private List<String> logos;
    private List<String> posters;
}
