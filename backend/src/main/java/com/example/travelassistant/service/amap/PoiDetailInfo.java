package com.example.travelassistant.service.amap;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;

/**
 * 高德 POI 完整详情（含营业时间、评分、门票/人均消费、电话、标签与多张实景图）。
 */
public record PoiDetailInfo(
        String standardName,
        String city,
        String address,
        BigDecimal longitude,
        BigDecimal latitude,
        String rating,
        String cost,
        String openTime,
        String tel,
        String tag,
        List<String> photos
) {
    public static PoiDetailInfo empty() {
        return new PoiDetailInfo(null, null, null, null, null, null, null, null, null, null, Collections.emptyList());
    }

    public boolean hasData() {
        return standardName != null || address != null || (photos != null && !photos.isEmpty());
    }
}
