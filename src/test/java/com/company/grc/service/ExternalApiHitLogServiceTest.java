package com.company.grc.service;

import com.company.grc.controller.ExternalApiHitController;
import com.company.grc.dto.ExternalApiHitDto;
import com.company.grc.entity.ExternalApiHitLogEntity;
import com.company.grc.repository.ExternalApiHitLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Purely mocked unit & MockMvc tests for ExternalApiHitLogService, RpacpcApiService,
 * DeepvueApiService, and ExternalApiHitController (zero outbound HTTP calls).
 */
class ExternalApiHitLogServiceTest {

    private ExternalApiHitLogRepository repository;
    private ExternalApiHitLogService hitLogService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        repository = Mockito.mock(ExternalApiHitLogRepository.class);
        hitLogService = new ExternalApiHitLogService(repository);
        mockMvc = MockMvcBuilders.standaloneSetup(new ExternalApiHitController(hitLogService)).build();

        when(repository.save(any(ExternalApiHitLogEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void testRpacpcLogsAllThreeApiTypesCleanly() {
        RestTemplate restTemplate = Mockito.mock(RestTemplate.class);
        RpacpcApiService rpacpc = new RpacpcApiService(restTemplate, hitLogService);
        ReflectionTestUtils.setField(rpacpc, "baseUrl", "https://mock.rpacpc.local");
        ReflectionTestUtils.setField(rpacpc, "gstEndpoint", "/services/bv010");
        ReflectionTestUtils.setField(rpacpc, "msmeEndpoint", "/services/bv008");
        ReflectionTestUtils.setField(rpacpc, "panToGstEndpoint", "/services/bv012");
        ReflectionTestUtils.setField(rpacpc, "token", "test-token");
        ReflectionTestUtils.setField(rpacpc, "secretKey", "test-secret");
        ReflectionTestUtils.setField(rpacpc, "dailyLimit", 50);

        when(restTemplate.postForEntity(contains("/services/bv010"), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("{\"status\":\"SUCCESS\",\"data\":{}}"));
        when(restTemplate.postForEntity(contains("/services/bv008"), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("{\"status\":\"SUCCESS\",\"msme_status\":\"YES\"}"));
        when(restTemplate.postForEntity(contains("/services/bv012"), any(HttpEntity.class), eq(String.class)))
                .thenThrow(new HttpClientErrorException(HttpStatus.BAD_REQUEST, "Bad PAN"));

        rpacpc.fetchGstDetails("27ABCDE1234F1Z5");
        rpacpc.fetchMsmeByPan("ABCDE1234F");
        assertThrows(RuntimeException.class, () -> rpacpc.fetchGstinsByPan("ABCDE1234F"));

        ArgumentCaptor<ExternalApiHitLogEntity> captor = ArgumentCaptor.forClass(ExternalApiHitLogEntity.class);
        verify(repository, times(3)).save(captor.capture());

        List<ExternalApiHitLogEntity> saved = captor.getAllValues();
        assertEquals(ExternalApiHitLogEntity.TYPE_GST_TO_COMPANY, saved.get(0).getApiType());
        assertEquals(ExternalApiHitLogEntity.PROVIDER_RPACPC, saved.get(0).getProvider());
        assertEquals("27ABCDE1234F1Z5", saved.get(0).getIdentifier());
        assertTrue(saved.get(0).isSuccess());
        assertEquals(200, saved.get(0).getHttpStatus());

        assertEquals(ExternalApiHitLogEntity.TYPE_MSME_UPDATE, saved.get(1).getApiType());
        assertEquals("/services/bv008", saved.get(1).getEndpoint());
        assertEquals("ABCDE1234F", saved.get(1).getIdentifier());
        assertTrue(saved.get(1).isSuccess());

        assertEquals(ExternalApiHitLogEntity.TYPE_PAN_TO_GST, saved.get(2).getApiType());
        assertEquals("/services/bv012", saved.get(2).getEndpoint());
        assertFalse(saved.get(2).isSuccess());
        assertEquals(400, saved.get(2).getHttpStatus());
    }

    @Test
    void testDeepvueLogsGstToCompanyHit() {
        RestTemplate restTemplate = Mockito.mock(RestTemplate.class);
        DeepvueApiService deepvue = new DeepvueApiService(restTemplate, new ObjectMapper(), hitLogService);
        ReflectionTestUtils.setField(deepvue, "clientId", "cid");
        ReflectionTestUtils.setField(deepvue, "clientSecret", "csec");
        ReflectionTestUtils.setField(deepvue, "apiKey", "apikey");
        ReflectionTestUtils.setField(deepvue, "cachedToken", "cached-token");
        ReflectionTestUtils.setField(deepvue, "tokenExpiresAt", LocalDateTime.now().plusMinutes(10));

        when(restTemplate.exchange(contains("gstin_number=27ABCDE1234F1Z5"), eq(HttpMethod.GET), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("{\"sub_code\":\"SUCCESS\",\"message\":\"ok\",\"data\":{\"gstin\":\"27ABCDE1234F1Z5\"}}"));

        deepvue.fetchGstDetails("27ABCDE1234F1Z5");

        ArgumentCaptor<ExternalApiHitLogEntity> captor = ArgumentCaptor.forClass(ExternalApiHitLogEntity.class);
        verify(repository, times(1)).save(captor.capture());
        ExternalApiHitLogEntity saved = captor.getValue();
        assertEquals(ExternalApiHitLogEntity.TYPE_GST_TO_COMPANY, saved.getApiType());
        assertEquals(ExternalApiHitLogEntity.PROVIDER_DEEPVUE, saved.getProvider());
        assertEquals("27ABCDE1234F1Z5", saved.getIdentifier());
        assertTrue(saved.isSuccess());
    }

    @Test
    void testDailyStatsEndpointAggregatesCaseInsensitiveSqlKeys() throws Exception {
        LocalDate today = LocalDate.now();
        LocalDate yesterday = today.minusDays(1);

        Map<String, Object> todayRow = new HashMap<>();
        todayRow.put("calldate", java.sql.Date.valueOf(today));
        todayRow.put("msmehits", 5L);
        todayRow.put("gsttocompanyhits", 12L);
        todayRow.put("pantogsthits", 3L);
        todayRow.put("totalhits", 20L);
        todayRow.put("successhits", 19L);
        todayRow.put("failedhits", 1L);

        Map<String, Object> yestRow = new HashMap<>();
        yestRow.put("calldate", java.sql.Date.valueOf(yesterday));
        yestRow.put("msmehits", 2L);
        yestRow.put("gsttocompanyhits", 4L);
        yestRow.put("pantogsthits", 1L);
        yestRow.put("totalhits", 7L);
        yestRow.put("successhits", 7L);
        yestRow.put("failedhits", 0L);

        when(repository.getDailyHitSummary(any(LocalDate.class), any(LocalDate.class)))
                .thenReturn(List.of(todayRow, yestRow));
        when(repository.findByCallDateBetweenOrderByCalledAtDescIdDesc(any(LocalDate.class), any(LocalDate.class), any(Pageable.class)))
                .thenReturn(List.of(
                        ExternalApiHitLogEntity.builder()
                                .id(101L)
                                .apiType(ExternalApiHitLogEntity.TYPE_MSME_UPDATE)
                                .provider(ExternalApiHitLogEntity.PROVIDER_RPACPC)
                                .endpoint("/services/bv008")
                                .identifier("ABCDE1234F")
                                .callDate(today)
                                .calledAt(LocalDateTime.now())
                                .httpStatus(200)
                                .success(true)
                                .latencyMs(240L)
                                .build()
                ));

        mockMvc.perform(get("/api/admin/api-hits/daily").param("days", "7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.today.msmeHits").value(5))
                .andExpect(jsonPath("$.today.gstToCompanyHits").value(12))
                .andExpect(jsonPath("$.today.panToGstHits").value(3))
                .andExpect(jsonPath("$.today.totalHits").value(20))
                .andExpect(jsonPath("$.periodTotals.msmeHits").value(7))
                .andExpect(jsonPath("$.periodTotals.gstToCompanyHits").value(16))
                .andExpect(jsonPath("$.periodTotals.panToGstHits").value(4))
                .andExpect(jsonPath("$.periodTotals.totalHits").value(27))
                .andExpect(jsonPath("$.dailyRows.length()").value(2))
                .andExpect(jsonPath("$.recentLogs[0].identifier").value("ABCDE1234F"))
                .andExpect(jsonPath("$.recentLogs[0].calledAt").value(org.hamcrest.Matchers.endsWith("+05:30")));
    }
}
