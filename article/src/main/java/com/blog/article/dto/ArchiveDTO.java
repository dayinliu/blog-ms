package com.blog.article.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.List;

/** 归档（契约 v1.0：[{year, months:[{month, items:[{id,title,date}]}]}]，按 PUBLISHED 的 createdAt 分组）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ArchiveDTO {

    private Integer year;
    private List<ArchiveMonth> months;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ArchiveMonth {

        private Integer month;
        private List<ArchiveItem> items;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ArchiveItem {

        private Long id;
        private String title;
        private LocalDate date;
    }
}
