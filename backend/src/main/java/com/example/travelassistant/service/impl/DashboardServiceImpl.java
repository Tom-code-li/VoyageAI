package com.example.travelassistant.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.travelassistant.common.ItineraryStatus;
import com.example.travelassistant.dto.DashboardSummaryVO;
import com.example.travelassistant.entity.Itinerary;
import com.example.travelassistant.entity.ItineraryDetail;
import com.example.travelassistant.mapper.AttractionMapper;
import com.example.travelassistant.mapper.ItineraryDetailMapper;
import com.example.travelassistant.mapper.ItineraryMapper;
import com.example.travelassistant.mapper.UserMapper;
import com.example.travelassistant.service.DashboardService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 数据看板服务实现。
 * 统计已正式保存的行程与真实的平均每条行程景点数，排除未保存的会话草稿。
 */
@Service
@RequiredArgsConstructor
public class DashboardServiceImpl implements DashboardService {

    private final AttractionMapper attractionMapper;
    private final ItineraryMapper itineraryMapper;
    private final ItineraryDetailMapper itineraryDetailMapper;
    private final UserMapper userMapper;

    @Override
    public DashboardSummaryVO getSummary(Long userId) {
        DashboardSummaryVO summary = new DashboardSummaryVO();
        summary.setAttractionCount(attractionMapper.selectCount(null));
        summary.setUserCount(getTotalUserCount());

        List<Itinerary> savedItineraries = itineraryMapper.selectList(new LambdaQueryWrapper<Itinerary>()
                .select(Itinerary::getId)
                .eq(userId != null, Itinerary::getUserId, userId)
                .and(wrapper -> wrapper.eq(Itinerary::getStatus, ItineraryStatus.SAVED).or().isNull(Itinerary::getStatus)));

        long itineraryCount = savedItineraries.size();
        summary.setItineraryCount(itineraryCount);

        if (itineraryCount > 0) {
            List<Long> savedIds = savedItineraries.stream().map(Itinerary::getId).toList();
            long detailCount = itineraryDetailMapper.selectCount(new LambdaQueryWrapper<ItineraryDetail>()
                    .in(ItineraryDetail::getItineraryId, savedIds));
            summary.setAvgAttractionsPerItinerary(BigDecimal.valueOf(detailCount)
                    .divide(BigDecimal.valueOf(itineraryCount), 1, RoundingMode.HALF_UP));
        } else {
            summary.setAvgAttractionsPerItinerary(BigDecimal.ZERO);
        }
        return summary;
    }

    @Override
    public long getTotalUserCount() {
        Long total = userMapper.selectTotalUserCount();
        return total == null ? 0L : total;
    }
}
