package com.blog.comment.entity;

/** 评论状态常量（契约 v1.0：PENDING/APPROVED/REJECTED）。 */
public final class CommentStatus {

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";

    private CommentStatus() {
    }

    public static boolean isValid(String status) {
        return PENDING.equals(status) || APPROVED.equals(status) || REJECTED.equals(status);
    }
}
