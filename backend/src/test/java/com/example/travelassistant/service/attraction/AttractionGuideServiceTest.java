package com.example.travelassistant.service.attraction;

import com.example.travelassistant.dto.AttractionCandidateVO;
import com.example.travelassistant.dto.AttractionGuideResponse;
import com.example.travelassistant.entity.Attraction;
import com.example.travelassistant.mapper.AttractionMapper;
import com.example.travelassistant.service.ai.AiTravelClient;
import com.example.travelassistant.service.amap.AmapClient;
import com.example.travelassistant.service.amap.PoiDetailInfo;
import com.example.travelassistant.service.amap.PoiMetadata;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AttractionGuideServiceTest {

    @Mock
    private AttractionMapper attractionMapper;
    @Mock
    private AmapClient amapClient;
    @Mock
    private AiTravelClient aiTravelClient;

    private AttractionGuideService guideService;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        guideService = new AttractionGuideService(attractionMapper, amapClient, aiTravelClient);
        objectMapper = new ObjectMapper();
    }

    @Test
    void shouldCombineLocalPoiAndAiStructuredGuide() throws Exception {
        Attraction local = new Attraction();
        local.setId(1L);
        local.setCity("北京");
        local.setName("故宫博物院");
        local.setDescription("明清两代皇宫旧址。");
        local.setPlayTime(new BigDecimal("4.0"));
        local.setImageUrl("https://img.example.com/local.jpg");
        local.setLongitude(new BigDecimal("116.397477"));
        local.setLatitude(new BigDecimal("39.908692"));
        when(attractionMapper.selectById(1L)).thenReturn(local);

        PoiDetailInfo poiDetail = new PoiDetailInfo(
                "故宫博物院", "北京市", "景山前街4号",
                new BigDecimal("116.397477"), new BigDecimal("39.908692"),
                "4.9", "60", "08:30-17:00", "010-85007421", "世界遗产;博物馆",
                List.of("https://img.example.com/amap1.jpg"));
        when(amapClient.searchPoiDetail("北京", "故宫博物院")).thenReturn(poiDetail);
        when(aiTravelClient.isAiReady()).thenReturn(true);

        String aiJson = """
                {
                  "highlights": ["太和殿中轴线建筑群", "珍宝馆与钟表馆"],
                  "tips": ["需提前 7 天在小程序预约"],
                  "nearbyFood": ["四季民福烤鸭故宫店"],
                  "transportAdvice": "乘坐地铁1号线至天安门东站步行入园。"
                }
                """;
        when(aiTravelClient.generateAttractionGuide(eq("北京"), eq("故宫博物院"), any(), eq(poiDetail)))
                .thenReturn(Optional.of(objectMapper.readTree(aiJson)));

        AttractionGuideResponse response = guideService.getAttractionGuide("故宫博物院", "北京", 1L);

        assertTrue(response.isAiGenerated());
        assertEquals("4.9", response.getRating());
        assertEquals("08:30-17:00", response.getOpenTime());
        assertEquals(2, response.getPhotos().size());
        assertEquals(2, response.getHighlights().size());
        assertEquals("需提前 7 天在小程序预约", response.getTips().get(0));
        assertTrue(response.getBaikeUrl().startsWith("https://baike.baidu.com/item/"));
        assertTrue(response.getAmapUrl().contains("116.397477,39.908692"));
    }

    @Test
    void shouldBuildStructuredLocalFallbackGuideWhenAiDisabled() {
        when(attractionMapper.selectOne(any())).thenReturn(null);
        when(amapClient.searchPoiDetail("成都", "宽窄巷子")).thenReturn(PoiDetailInfo.empty());
        when(aiTravelClient.isAiReady()).thenReturn(false);
        when(aiTravelClient.generateAttractionGuide(any(), any(), any(), any())).thenReturn(Optional.empty());

        AttractionGuideResponse response = guideService.getAttractionGuide("宽窄巷子", "成都", null);

        assertFalse(response.isAiGenerated());
        assertFalse(response.getHighlights().isEmpty());
        assertFalse(response.getTips().isEmpty());
        assertFalse(response.getNearbyFood().isEmpty());
        assertTrue(response.getAmapUrl().startsWith("https://ditu.amap.com/search?query="));
    }

    @Test
    void shouldMergeLocalAndAmapCandidatesWithoutDuplicates() {
        Attraction local = new Attraction();
        local.setId(4L);
        local.setCity("成都");
        local.setName("武侯祠");
        local.setPlayTime(new BigDecimal("2.5"));
        when(attractionMapper.selectList(any())).thenReturn(List.of(local));
        when(amapClient.isConfigured()).thenReturn(true);
        when(amapClient.searchPois(eq("成都"), eq("武侯"), anyInt())).thenReturn(List.of(
                new PoiMetadata("武侯祠", new BigDecimal("104.048606"), new BigDecimal("30.641994"), null, "武侯祠大街231号"),
                new PoiMetadata("锦里古街", new BigDecimal("104.050100"), new BigDecimal("30.642500"), null, "武侯祠大街231号附1号")
        ));

        List<AttractionCandidateVO> candidates = guideService.searchCandidates("成都", "武侯", 5);

        assertEquals(2, candidates.size());
        assertEquals("LOCAL", candidates.get(0).getSource());
        assertEquals("武侯祠", candidates.get(0).getName());
        assertEquals("AMAP", candidates.get(1).getSource());
        assertEquals("锦里古街", candidates.get(1).getName());
    }
}
