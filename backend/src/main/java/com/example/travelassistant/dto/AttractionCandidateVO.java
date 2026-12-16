package com.example.travelassistant.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 景点搜索候选条目（融合本地图鉴与高德 POI），供前端手动加点与编辑页自动补全使用。
 */
@Data
public class AttractionCandidateVO {

    private Long attractionId;
    private String name;
    private String city;
    private String address;
    private String description;
    private BigDecimal suggestedHours;
    private BigDecimal longitude;
    private BigDecimal latitude;
    private String imageUrl;
    /** 来源：LOCAL 或 AMAP */
    private String source;
}
