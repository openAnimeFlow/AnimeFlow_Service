package com.ligg.flowclient.module.dto;

import lombok.Data;

/** 壁纸墙联表查询结果，图片字段保留数据库 JSON。 */
@Data
public class SubjectWallpaperRow {
    private Integer subjectId;
    private String name;
    private String nameCn;
    private Integer rank;
    private String date;
    private String backdrops;
    private String logos;
    private String posters;
}
