package com.example.travelassistant.common;

/**
 * 行程状态常量，用于区分会话草稿态与用户已确认保存态。
 */
public final class ItineraryStatus {

    private ItineraryStatus() {
    }

    /** AI 会话中的草稿，尚未点击“保存至我的行程”。 */
    public static final String DRAFT = "DRAFT";

    /** 用户确认保存的正式行程。 */
    public static final String SAVED = "SAVED";

    public static boolean isSaved(String status) {
        return status == null || SAVED.equalsIgnoreCase(status);
    }
}
