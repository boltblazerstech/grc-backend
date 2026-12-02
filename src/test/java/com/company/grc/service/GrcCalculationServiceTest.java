package com.company.grc.service;

import com.company.grc.config.GrcScoreConfig;
import com.company.grc.controller.GrcController;
import com.company.grc.dto.ApiDto;
import com.company.grc.dto.MsmeDto;
import com.company.grc.entity.GrcScoreEntity;
import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.repository.GrcScoreRepository;
import com.company.grc.repository.GstDetailsRepository;
import com.company.grc.repository.Gstr7FilingDetailRepository;
import com.company.grc.repository.Gstr7ReviewRepository;
import com.company.grc.repository.HsnCategoryRepository;
import com.company.grc.repository.PanHsnConfigRepository;
import com.company.grc.rule.GrcRuleEngine;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Purely mocked unit & MockMvc tests verifying POST /api/grc/calculate returns MSME payload
 * without making live external API calls (₹0 cost).
 */
public class GrcCalculationServiceTest {

    private GstFetchService gstFetchService;
    private GrcRuleEngine ruleEngine;
    private GrcScoreRepository grcScoreRepository;
    private GstDetailsRepository gstDetailsRepository;
    private MsmeService msmeService;
    private GrcCalculationService grcCalculationService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        gstFetchService = Mockito.mock(GstFetchService.class);
        ruleEngine = Mockito.mock(GrcRuleEngine.class);
        grcScoreRepository = Mockito.mock(GrcScoreRepository.class);
        gstDetailsRepository = Mockito.mock(GstDetailsRepository.class);
        PanHsnConfigRepository panHsnConfigRepository = Mockito.mock(PanHsnConfigRepository.class);
        HsnCategoryRepository hsnCategoryRepository = Mockito.mock(HsnCategoryRepository.class);
        Gstr7FilingDetailRepository gstr7FilingDetailRepository = Mockito.mock(Gstr7FilingDetailRepository.class);
        Gstr7ReviewRepository gstr7ReviewRepository = Mockito.mock(Gstr7ReviewRepository.class);
        msmeService = Mockito.mock(MsmeService.class);

        GrcScoreConfig scoreConfig = new GrcScoreConfig();

        grcCalculationService = new GrcCalculationService(
                gstFetchService,
                ruleEngine,
                grcScoreRepository,
                gstDetailsRepository,
                scoreConfig,
                panHsnConfigRepository,
                hsnCategoryRepository,
                gstr7FilingDetailRepository,
                gstr7ReviewRepository,
                msmeService
        );
        ReflectionTestUtils.setField(grcCalculationService, "frontendBaseUrl", "https://grc.scrapli.in");

        GrcController controller = new GrcController(
                grcCalculationService,
                Mockito.mock(GrcRuleConfigService.class),
                gstFetchService,
                Mockito.mock(EntityManager.class),
                Mockito.mock(JdbcTemplate.class)
        );
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void testCalculateScoreCacheHitIncludesMsmeDetails() {
        String gstin = "27ABCDE1234F1Z5";
        LocalDateTime now = LocalDateTime.now();

        when(grcScoreRepository.findById(gstin)).thenReturn(Optional.of(
                GrcScoreEntity.builder().gstin(gstin).score(12).calculatedAt(now).build()
        ));
        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.of(
                GstDetailsEntity.builder().gstin(gstin).gstr7Status("Regular without delay").build()
        ));

        MsmeDto.MsmeDetailsResponse msme = MsmeDto.MsmeDetailsResponse.builder()
                .gstin(gstin)
                .panNumber("ABCDE1234F")
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-MH-01-0001234")
                .enterpriseName("SYNTHETIC TECH LLP")
                .enterpriseType("Small")
                .fromDatabase(true)
                .source("DATABASE")
                .dailyAutoQuotaRemaining(50L)
                .build();
        when(msmeService.getMsmeDetails(gstin, false, false)).thenReturn(msme);

        ApiDto.GrcResponse res = grcCalculationService.calculateScore(gstin);

        assertEquals(gstin, res.getGstin());
        assertEquals(12, res.getGrcScore());
        assertEquals(now, res.getCalculatedAt());
        assertEquals("Regular with no delays", res.getGstr7FilingStatus());
        assertEquals("https://grc.scrapli.in/vendor-report/27ABCDE1234F1Z5", res.getReportUrl());
        assertNotNull(res.getMsme());
        assertEquals("VERIFIED", res.getMsme().getMsmeStatus());
        assertEquals("UDYAM-MH-01-0001234", res.getMsme().getUdyamNumber());
        verify(gstFetchService, never()).getGstDetails(anyString());
        verify(msmeService).getMsmeDetails(gstin, false, false);
    }

    @Test
    void testCalculateScoreReturnsNaWhenGstr7StatusIsNa() {
        String gstin = "27ABCDE1234F1Z5";
        LocalDateTime now = LocalDateTime.now();

        GstDetailsEntity details = GstDetailsEntity.builder()
                .gstin(gstin)
                .apiError(false)
                .gstStatus("Active")
                .gstr7Status("NA")
                .build();

        when(grcScoreRepository.findById(gstin))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(GrcScoreEntity.builder().gstin(gstin).score(18).calculatedAt(now).build()));
        when(gstDetailsRepository.findById(gstin))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(details))
                .thenReturn(Optional.of(details));
        when(gstFetchService.getGstDetails(gstin)).thenReturn(details);
        when(ruleEngine.calculateScore(details)).thenReturn(new BigDecimal("18"));

        MsmeDto.MsmeDetailsResponse fetchedMsme = MsmeDto.MsmeDetailsResponse.builder()
                .gstin(gstin)
                .panNumber("ABCDE1234F")
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-MH-01-0009999")
                .fromDatabase(false)
                .source("RPACPC_BV008")
                .dailyAutoQuotaRemaining(49L)
                .build();
        when(msmeService.getMsmeDetails(gstin, false, false)).thenReturn(fetchedMsme);

        ApiDto.GrcResponse res = grcCalculationService.calculateScore(gstin);

        assertEquals("NA", res.getGrcScore());
        assertEquals("NA", res.getCalculatedAt());
        assertEquals("NA", res.getGstr7FilingStatus());
        assertEquals("https://grc.scrapli.in/vendor-report/27ABCDE1234F1Z5", res.getReportUrl());
        assertNotNull(res.getMsme());
        assertEquals("RPACPC_BV008", res.getMsme().getSource());
        assertEquals("UDYAM-MH-01-0009999", res.getMsme().getUdyamNumber());
    }

    @Test
    void testCalculateScoreSurvivesGracefullyWhenMsmeFails() {
        String gstin = "27ABCDE1234F1Z5";

        when(grcScoreRepository.findById(gstin)).thenReturn(Optional.of(
                GrcScoreEntity.builder().gstin(gstin).score(20).calculatedAt(LocalDateTime.now()).build()
        ));
        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.of(
                GstDetailsEntity.builder().gstin(gstin).gstr7Status("Missed").gstr7MissedCount(2).build()
        ));
        when(msmeService.getMsmeDetails(gstin, false, false))
                .thenThrow(new RuntimeException("Simulated transient MSME failure"));

        ApiDto.GrcResponse res = grcCalculationService.calculateScore(gstin);

        assertEquals(20, res.getGrcScore());
        assertEquals("2 missed", res.getGstr7FilingStatus());
        assertNotNull(res.getMsme());
        assertEquals("DATA_UNAVAILABLE", res.getMsme().getMsmeStatus());
        assertEquals("MSME_LOOKUP_ERROR", res.getMsme().getSource());
        assertFalse(res.getMsme().isFromDatabase());
    }

    @Test
    void testControllerPostCalculateSerializesMsmeAndNaRules() throws Exception {
        String gstin = "27ABCDE1234F1Z5";

        when(grcScoreRepository.findById(gstin)).thenReturn(Optional.of(
                GrcScoreEntity.builder().gstin(gstin).score(12).calculatedAt(LocalDateTime.now()).build()
        ));
        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.empty());
        when(msmeService.getMsmeDetails(gstin, false, false)).thenReturn(
                MsmeDto.MsmeDetailsResponse.builder()
                        .gstin(gstin)
                        .panNumber("ABCDE1234F")
                        .msmeStatus("VERIFIED")
                        .udyamNumber("UDYAM-MH-01-0001234")
                        .enterpriseType("Micro")
                        .fromDatabase(false)
                        .source("RPACPC_BV008")
                        .dailyAutoQuotaRemaining(49L)
                        .build()
        );

        mockMvc.perform(post("/api/grc/calculate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gstin\":\"27ABCDE1234F1Z5\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gstin").value(gstin))
                .andExpect(jsonPath("$.grcScore").value("NA"))
                .andExpect(jsonPath("$.calculatedAt").value("NA"))
                .andExpect(jsonPath("$.gstr7FilingStatus").value("NA"))
                .andExpect(jsonPath("$.reportUrl").value("https://grc.scrapli.in/vendor-report/27ABCDE1234F1Z5"))
                .andExpect(jsonPath("$.msme.msmeStatus").value("VERIFIED"))
                .andExpect(jsonPath("$.msme.udyamNumber").value("UDYAM-MH-01-0001234"))
                .andExpect(jsonPath("$.msme.enterpriseType").value("Micro"))
                .andExpect(jsonPath("$.msme.dailyAutoQuotaRemaining").value(49));

        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.of(
                GstDetailsEntity.builder().gstin(gstin).gstr7Status("Regular without delay").build()
        ));

        mockMvc.perform(post("/api/grc/calculate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gstin\":\"27ABCDE1234F1Z5\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grcScore").value(12))
                .andExpect(jsonPath("$.gstr7FilingStatus").value("Regular with no delays"));
    }
}
