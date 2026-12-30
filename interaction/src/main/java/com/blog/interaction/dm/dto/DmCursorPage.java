package com.blog.interaction.dm.dto;

import lombok.Data;

import java.util.List;

/** 私信游标分页（DM v1.0 §4.2）：仅私信使用，其他既有分页契约不变。 */
@Data
public class DmCursorPage<T> {

    private List<T> list;

    /** 游标绑定当前用户与分组，不允许跨用户/跨分组复用；无更多为 null。 */
    private String nextCursor;

    private boolean hasMore;

    public static <T> DmCursorPage<T> of(List<T> list, String nextCursor, boolean hasMore) {
        DmCursorPage<T> page = new DmCursorPage<>();
        page.list = list;
        page.nextCursor = nextCursor;
        page.hasMore = hasMore;
        return page;
    }

    /** 游标编码：lastMessageAt 毫秒 | conversationId（Long 以十进制字符串参与序列化由调用方保证）。 */
    public static String encodeCursor(long lastMessageAtMillis, long conversationId) {
        return lastMessageAtMillis + "|" + conversationId;
    }

    /** 游标解析：非法格式返回 null（由调用方决定视为首页或 40001）。 */
    public static long[] decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        String[] parts = cursor.split("\\|");
        if (parts.length != 2) {
            return null;
        }
        try {
            return new long[]{Long.parseLong(parts[0]), Long.parseLong(parts[1])};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
