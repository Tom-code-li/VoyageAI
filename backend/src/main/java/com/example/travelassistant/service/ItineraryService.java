package com.example.travelassistant.service;

import com.example.travelassistant.dto.AgentSessionResponse;
import com.example.travelassistant.dto.AiGenerateRequest;
import com.example.travelassistant.dto.ChatMessageDTO;
import com.example.travelassistant.dto.DayRoutePlanResponse;
import com.example.travelassistant.dto.ItineraryDetailResponse;
import com.example.travelassistant.dto.ItineraryListItemVO;
import com.example.travelassistant.dto.ItinerarySaveResponse;
import com.example.travelassistant.dto.RoutePlanRequest;
import com.example.travelassistant.dto.SaveItineraryRequest;
import com.example.travelassistant.service.ai.PlannerProgressListener;

import java.util.List;

public interface ItineraryService {

    AgentSessionResponse generateDraft(AiGenerateRequest request);

    AgentSessionResponse generateDraft(AiGenerateRequest request, PlannerProgressListener progressListener);

    ItinerarySaveResponse saveItinerary(SaveItineraryRequest request);

    DayRoutePlanResponse planDayRoute(RoutePlanRequest request);

    ItineraryDetailResponse getItineraryDetail(Long id);

    List<ChatMessageDTO> listItineraryMessages(Long itineraryId);

    List<ItineraryListItemVO> listUserItineraries(Long userId);

    void deleteDetail(Long detailId);

    void deleteItinerary(Long itineraryId);
}
