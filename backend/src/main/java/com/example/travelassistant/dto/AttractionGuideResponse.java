package com.example.travelassistant.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 结构化景点详情与攻略卡片响应，用于替代易被拦截的百度百科 iframe。
 */
@Data
public class AttractionGuideResponse {

    private Long attractionId;
    private String name;
    private String city;
    private String description;
    private BigDecimal suggestedHours;
    private Integer referenceCount;
    private BigDecimal longitude;
    private BigDecimal latitude;

    /** 高德 POI 补充信息 */
    private String address;
    private String rating;
    private String cost;
    private String openTime;
    private String tel;
    private String tag;
    private List<String> photos = new ArrayList<>();

    /** 结构化游玩攻略 */
    private List<String> highlights = new ArrayList<>();
    private List<String> tips = new ArrayList<>();
    private List<String> nearbyFood = new ArrayList<>();
    private String transportAdvice;
    private boolean aiGenerated;

    /** 外部直达链接 */
    private String baikeUrl;
    private String amapUrl;
}
