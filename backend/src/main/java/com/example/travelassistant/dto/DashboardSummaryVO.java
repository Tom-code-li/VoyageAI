package com.example.travelassistant.dto;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class DashboardSummaryVO {

    private long attractionCount;
    private long itineraryCount;
    private long userCount;
    private BigDecimal avgAttractionsPerItinerary = BigDecimal.ZERO;
}
