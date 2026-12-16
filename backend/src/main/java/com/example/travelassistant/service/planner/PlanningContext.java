package com.example.travelassistant.service.planner;

import java.time.LocalDate;

/**
 * 归一化后的单次规划上下文。
 */
public record PlanningContext(
        String destination,
        LocalDate startDate,
        LocalDate endDate,
        Integer totalDays
) {
}
