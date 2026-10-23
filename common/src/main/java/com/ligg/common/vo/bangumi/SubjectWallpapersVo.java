package com.ligg.common.vo.bangumi;

import lombok.Data;

import java.util.List;

/** 按番剧分页的壁纸墙；total 为番剧数，totalPages 为页数。 */
@Data
public class SubjectWallpapersVo {
    private List<Item> data;
    private int page;
    private int pageSize;
    private long total;
    private long totalPages;

    @Data
    public static class Item {
        private Integer subjectId;
        private String name;
        private String nameCn;
        private Integer rank;
        private String date;
        private List<String> backdrops;
        private List<String> logos;
        private List<String> posters;
    }
}
