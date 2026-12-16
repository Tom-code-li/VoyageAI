package com.example.travelassistant.service.amap;

import java.math.BigDecimal;

/**
 * 高德 POI 标准元数据。
 */
public record PoiMetadata(
        String standardName,
        BigDecimal longitude,
        BigDecimal latitude,
        String imageUrl,
        String address
) {
    public static PoiMetadata empty() {
        return new PoiMetadata(null, null, null, null, null);
    }

    public boolean hasCoordinates() {
        return longitude != null && latitude != null;
    }
}
