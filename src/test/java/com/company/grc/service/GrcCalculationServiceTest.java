package com.company.grc.service;

import com.company.grc.config.GrcScoreConfig;
import com.company.grc.controller.GrcController;
import com.company.grc.dto.ApiDto;
import com.company.grc.exception.GlobalExceptionHandler;
import com.company.grc.dto.MsmeDto;
import com.company.grc.entity.GrcScoreEntity;
import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.entity.MsmeDetailsEntity;
import com.company.grc.repository.GrcScoreRepository;
import com.company.grc.repository.GstDetailsRepository;
import com.company.grc.repository.Gstr7FilingDetailRepository;
import com.company.grc.repository.Gstr7ReviewRepository;
import com.company.grc.repository.HsnCategoryRepository;
import com.company.grc.repository.MsmeDetailsRepository;
import com.company.grc.repository.PanHsnConfigRepository;
import com.company.grc.rule.GrcRuleEngine;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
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
    private MsmeDetailsRepository msmeDetailsRepository;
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
        msmeDetailsRepository = Mockito.mock(MsmeDetailsRepository.class);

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
                msmeService,
                msmeDetailsRepository
        );
        ReflectionTestUtils.setField(grcCalculationService, "frontendBaseUrl", "https://grc.scrapli.in");

        GrcController controller = new GrcController(
                grcCalculationService,
                Mockito.mock(GrcRuleConfigService.class),
                gstFetchService,
                Mockito.mock(DirectApiUpdateService.class),
                Mockito.mock(EntityManager.class),
                Mockito.mock(JdbcTemplate.class)
        );
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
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
        verify(msmeService, never()).getMsmeFromDatabaseOnly(anyString());
    }

    @Test
    void testCalculateScoreExistingVendorMissingMsmeAutoFetchesFromApi() {
        String gstin = "06AALCG4231D1ZY";
        LocalDateTime now = LocalDateTime.now();

        when(grcScoreRepository.findById(gstin)).thenReturn(Optional.of(
                GrcScoreEntity.builder().gstin(gstin).score(22).calculatedAt(now).build()
        ));
        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.of(
                GstDetailsEntity.builder().gstin(gstin).gstr7Status("Missed").gstr7MissedCount(1).build()
        ));

        MsmeDto.MsmeDetailsResponse autoFetchedMsme = MsmeDto.MsmeDetailsResponse.builder()
                .gstin(gstin)
                .panNumber("AALCG4231D")
                .msmeStatus("NO")
                .fromDatabase(false)
                .source("RPACPC_BV008")
                .dailyAutoQuotaRemaining(39L)
                .build();
        when(msmeService.getMsmeDetails(gstin, false, false)).thenReturn(autoFetchedMsme);

        ApiDto.GrcResponse res = grcCalculationService.calculateScore(gstin);

        assertEquals(22, res.getGrcScore());
        assertEquals("1 missed", res.getGstr7FilingStatus());
        assertNotNull(res.getMsme());
        assertEquals("NO", res.getMsme().getMsmeStatus());
        assertEquals("RPACPC_BV008", res.getMsme().getSource());
        verify(gstFetchService, never()).getGstDetails(anyString());
        verify(msmeService).getMsmeDetails(gstin, false, false);
    }

    @Test
    void testCalculateScoreNewGstinReturnsRealScoreEvenWhenGstr7StatusIsNa() {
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

        ApiDto.GrcResponse res = grcCalculationService.calculateScore(" 27abcde1234f1z5 ");

        assertEquals(gstin, res.getGstin());
        assertEquals(18, res.getGrcScore());
        assertEquals(now, res.getCalculatedAt());
        assertEquals("NA", res.getGstr7FilingStatus());
        assertEquals("https://grc.scrapli.in/vendor-report/27ABCDE1234F1Z5", res.getReportUrl());
        assertNotNull(res.getMsme());
        assertEquals("RPACPC_BV008", res.getMsme().getSource());
        assertEquals("UDYAM-MH-01-0009999", res.getMsme().getUdyamNumber());
    }

    @Test
    void testCalculateScoreReturnsNaOnlyWhenGstApiFailed() {
        String gstin = "09AAATI2622Q1ZC";
        LocalDateTime now = LocalDateTime.now();

        when(grcScoreRepository.findById(gstin)).thenReturn(Optional.of(
                GrcScoreEntity.builder().gstin(gstin).score(15).calculatedAt(now).updatedBy("Error-Default").build()
        ));
        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.of(
                GstDetailsEntity.builder().gstin(gstin).apiError(true).build()
        ));
        when(msmeService.getMsmeDetails(gstin, false, false)).thenReturn(
                MsmeDto.MsmeDetailsResponse.builder()
                        .gstin(gstin)
                        .panNumber("AAATI2622Q")
                        .msmeStatus("NO")
                        .fromDatabase(true)
                        .source("DATABASE")
                        .build()
        );

        ApiDto.GrcResponse res = grcCalculationService.calculateScore(gstin);

        assertEquals("NA", res.getGrcScore());
        assertEquals("NA", res.getCalculatedAt());
        assertEquals("NA", res.getGstr7FilingStatus());
        assertEquals("NO", res.getMsme().getMsmeStatus());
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
                .andExpect(jsonPath("$.grcScore").value(12))
                .andExpect(jsonPath("$.calculatedAt").isNotEmpty())
                .andExpect(jsonPath("$.gstr7FilingStatus").value("NA"))
                .andExpect(jsonPath("$.reportUrl").value("https://grc.scrapli.in/vendor-report/27ABCDE1234F1Z5"))
                .andExpect(jsonPath("$.msme.msmeStatus").value("VERIFIED"))
                .andExpect(jsonPath("$.msme.udyamNumber").value("UDYAM-MH-01-0001234"))
                .andExpect(jsonPath("$.msme.enterpriseType").value("Micro"))
                .andExpect(jsonPath("$.msme.dailyAutoQuotaRemaining").value(49));

        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.of(
                GstDetailsEntity.builder().gstin(gstin).apiError(true).build()
        ));

        mockMvc.perform(post("/api/grc/calculate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gstin\":\"27ABCDE1234F1Z5\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.grcScore").value("NA"))
                .andExpect(jsonPath("$.calculatedAt").value("NA"))
                .andExpect(jsonPath("$.gstr7FilingStatus").value("NA"));
    }

    @Test
    void testGetDetailsAndAllDetailsAttachDbMsmeWithoutExternalApiCall() {
        String gstin = "27ABCDE1234F1Z5";
        GstDetailsEntity details = GstDetailsEntity.builder()
                .gstin(gstin)
                .panNumber("ABCDE1234F")
                .tradeName("SYNTHETIC WORKS")
                .delayCountGstr1(1)
                .delayedMonthsGstr1("Oct")
                .lastApiSync(LocalDateTime.now())
                .build();
        MsmeDetailsEntity msmeEntity = MsmeDetailsEntity.builder()
                .panNumber("ABCDE1234F")
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-MH-01-0001234")
                .build();
        MsmeDto.MsmeDetailsResponse msmeSummary = MsmeDto.MsmeDetailsResponse.builder()
                .panNumber("ABCDE1234F")
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-MH-01-0001234")
                .fromDatabase(true)
                .source("DATABASE")
                .build();

        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.of(details));
        when(gstDetailsRepository.findAll()).thenReturn(List.of(details));
        when(msmeDetailsRepository.findByGstinIgnoreCase(gstin)).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("ABCDE1234F"))
                .thenReturn(Optional.of(msmeEntity));
        when(msmeDetailsRepository.findAll()).thenReturn(List.of(msmeEntity));
        when(msmeService.toDatabaseSummary(msmeEntity)).thenReturn(msmeSummary);

        ApiDto.GstAppDetailsResponse single = grcCalculationService.getDetailsWithScore(gstin);
        List<ApiDto.GstAppDetailsResponse> all = grcCalculationService.getAllDetailsWithScores();

        assertNotNull(single.getMsme());
        assertEquals("UDYAM-MH-01-0001234", single.getMsme().getUdyamNumber());
        assertEquals(1, all.size());
        assertNotNull(all.get(0).getMsme());
        assertEquals("UDYAM-MH-01-0001234", all.get(0).getMsme().getUdyamNumber());
        assertEquals("Oct", all.get(0).getDelayedMonthsGstr1());
        assertNotNull(all.get(0).getLastApiSync());
        verify(msmeService, never()).getMsmeDetails(anyString(), anyBoolean(), anyBoolean());
        verify(msmeService, never()).getMsmeDetailsByPan(anyString(), anyBoolean(), anyBoolean());
    }

    @Test
    void testForceRecalculateUsesDbFirstMsmeAutoFetchWhenMissing() {
        String gstin = "27ABCDE1234F1Z5";
        LocalDateTime now = LocalDateTime.now();
        GstDetailsEntity details = GstDetailsEntity.builder()
                .gstin(gstin)
                .gstr7Status("Regular without delay")
                .build();

        when(gstFetchService.getGstDetails(gstin)).thenReturn(details);
        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.of(details));
        when(ruleEngine.calculateScore(details)).thenReturn(new BigDecimal("10"));
        when(grcScoreRepository.findById(gstin))
                .thenReturn(Optional.of(GrcScoreEntity.builder().gstin(gstin).score(10).calculatedAt(now).build()));
        when(msmeService.getMsmeDetails(gstin, false, false)).thenReturn(
                MsmeDto.MsmeDetailsResponse.builder()
                        .gstin(gstin)
                        .panNumber("ABCDE1234F")
                        .msmeStatus("NO")
                        .fromDatabase(false)
                        .source("RPACPC_BV008")
                        .dailyAutoQuotaRemaining(39L)
                        .build()
        );

        ApiDto.GrcResponse res = grcCalculationService.forceCalculateScore(gstin);

        assertEquals(10, res.getGrcScore());
        assertNotNull(res.getMsme());
        assertEquals("RPACPC_BV008", res.getMsme().getSource());
        verify(msmeService).getMsmeDetails(gstin, false, false);
        verify(msmeService, never()).getMsmeFromDatabaseOnly(anyString());
    }

    @Test
    void testBuildResponseAndUpdateReconcileStaleDelayedMonthsWhenCountZeroOrEdited() {
        String gstin = "27DAKPK9239Q1ZO";
        GstDetailsEntity details = GstDetailsEntity.builder()
                .gstin(gstin)
                .gstStatus("Active")
                .delayCountGstr1(0)
                .delayedMonthsGstr1("Jan")
                .delayCountGstr3b(0)
                .delayedMonthsGstr3b("Dec")
                .build();

        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.of(details));
        when(gstDetailsRepository.save(any(GstDetailsEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(ruleEngine.calculateScore(any())).thenReturn(new BigDecimal("14"));
        when(grcScoreRepository.findById(gstin)).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findByGstinIgnoreCase(gstin)).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("DAKPK9239Q"))
                .thenReturn(Optional.empty());

        ApiDto.GstAppDetailsResponse resp = grcCalculationService.getDetailsWithScore(gstin);
        assertEquals(0, resp.getDelayCountGstr1());
        assertNull(resp.getDelayedMonthsGstr1());
        assertEquals(0, resp.getDelayCountGstr3b());
        assertNull(resp.getDelayedMonthsGstr3b());

        // Changing delayCount manually from 3 -> 1 without delayedMonths clears stale months
        details.setDelayCountGstr3b(3);
        details.setDelayedMonthsGstr3b("Aug, Sep, Oct");
        ApiDto.GstDetailsUpdateRequest updateReq = new ApiDto.GstDetailsUpdateRequest();
        updateReq.setDelayCountGstr3b(1);
        updateReq.setUpdatedBy("Admin");

        ApiDto.GstAppDetailsResponse afterUpdate = grcCalculationService.updateGstDetails(gstin, updateReq);
        assertEquals(1, afterUpdate.getDelayCountGstr3b());
        assertNull(afterUpdate.getDelayedMonthsGstr3b());
    }

    @Test
    void testUpdateGstDetailsAddsEditsAndRemovesDelayedMonths() {
        String gstin = "06AETPS3527H1Z2";
        GstDetailsEntity details = GstDetailsEntity.builder()
                .gstin(gstin)
                .gstStatus("Active")
                .delayCountGstr1(1)
                .delayedMonthsGstr1("Jun")
                .delayCountGstr3b(2)
                .delayedMonthsGstr3b("Jul, Aug")
                .build();

        when(gstDetailsRepository.findById(gstin)).thenReturn(Optional.of(details));
        when(gstDetailsRepository.save(any(GstDetailsEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(ruleEngine.calculateScore(any())).thenReturn(new BigDecimal("18"));
        when(grcScoreRepository.findById(gstin)).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findByGstinIgnoreCase(gstin)).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("AETPS3527H"))
                .thenReturn(Optional.empty());

        // Add months to GSTR-1 and remove one month from GSTR-3B
        ApiDto.GstDetailsUpdateRequest addAndRemoveReq = new ApiDto.GstDetailsUpdateRequest();
        addAndRemoveReq.setDelayCountGstr1(3);
        addAndRemoveReq.setDelayedMonthsGstr1("Jun, Jul, Aug");
        addAndRemoveReq.setDelayCountGstr3b(1);
        addAndRemoveReq.setDelayedMonthsGstr3b("Jul");
        addAndRemoveReq.setUpdatedBy("Admin");

        ApiDto.GstAppDetailsResponse updated = grcCalculationService.updateGstDetails(gstin, addAndRemoveReq);
        assertEquals(3, updated.getDelayCountGstr1());
        assertEquals("Jun, Jul, Aug", updated.getDelayedMonthsGstr1());
        assertEquals(1, updated.getDelayCountGstr3b());
        assertEquals("Jul", updated.getDelayedMonthsGstr3b());

        // Removing all delayed months clears the months text cleanly
        ApiDto.GstDetailsUpdateRequest clearReq = new ApiDto.GstDetailsUpdateRequest();
        clearReq.setDelayCountGstr3b(0);
        clearReq.setDelayedMonthsGstr3b("");
        clearReq.setUpdatedBy("Admin");

        ApiDto.GstAppDetailsResponse cleared = grcCalculationService.updateGstDetails(gstin, clearReq);
        assertEquals(0, cleared.getDelayCountGstr3b());
        assertNull(cleared.getDelayedMonthsGstr3b());
    }

    @Test
    void testCalculateScoreNewGstinFromScrapDmsAutoFetchesGstGstr1Gstr3bGstr7AndMsme() {
        String gstin = "27NEWSC9999D1Z5";
        LocalDateTime now = LocalDateTime.now();
        Gstr7Service gstr7Service = Mockito.mock(Gstr7Service.class);

        GrcCalculationService service = new GrcCalculationService(
                gstFetchService,
                ruleEngine,
                grcScoreRepository,
                gstDetailsRepository,
                new GrcScoreConfig(),
                Mockito.mock(PanHsnConfigRepository.class),
                Mockito.mock(HsnCategoryRepository.class),
                Mockito.mock(Gstr7FilingDetailRepository.class),
                Mockito.mock(Gstr7ReviewRepository.class),
                msmeService,
                msmeDetailsRepository,
                gstr7Service
        );
        ReflectionTestUtils.setField(service, "frontendBaseUrl", "https://grc.scrapli.in");

        GstDetailsEntity initialDetails = GstDetailsEntity.builder()
                .gstin(gstin)
                .apiError(false)
                .gstStatus("Active")
                .delayCountGstr1(1)
                .delayCountGstr3b(0)
                .delayedMonthsGstr1("Oct")
                .build();
        GstDetailsEntity updatedWithGstr7 = GstDetailsEntity.builder()
                .gstin(gstin)
                .apiError(false)
                .gstStatus("Active")
                .delayCountGstr1(1)
                .delayCountGstr3b(0)
                .delayedMonthsGstr1("Oct")
                .gstdNo("27NEWSC9999D1D5")
                .gstr7Status("Regular with Delay")
                .gstr7DelayCount(2)
                .gstr7MissedCount(0)
                .gstr7LastUpdated(now)
                .build();

        when(grcScoreRepository.findById(gstin))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(GrcScoreEntity.builder().gstin(gstin).score(24).calculatedAt(now).build()));
        when(gstDetailsRepository.findById(gstin))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(updatedWithGstr7))
                .thenReturn(Optional.of(updatedWithGstr7));
        when(gstFetchService.getGstDetails(gstin)).thenReturn(initialDetails);
        when(ruleEngine.calculateScore(updatedWithGstr7)).thenReturn(new BigDecimal("24"));
        when(msmeService.getMsmeDetails(gstin, false, false)).thenReturn(
                MsmeDto.MsmeDetailsResponse.builder()
                        .gstin(gstin)
                        .panNumber("NEWSC9999D")
                        .msmeStatus("VERIFIED")
                        .udyamNumber("UDYAM-MH-01-0099999")
                        .fromDatabase(false)
                        .source("RPACPC_BV008")
                        .build()
        );

        ApiDto.GrcResponse res = service.calculateScore(gstin);

        assertEquals(24, res.getGrcScore());
        assertEquals("Regular with 2 delays", res.getGstr7FilingStatus());
        assertEquals("VERIFIED", res.getMsme().getMsmeStatus());

        InOrder order = inOrder(gstFetchService, gstr7Service, msmeService, ruleEngine);
        order.verify(gstFetchService).getGstDetails(gstin);
        order.verify(gstr7Service).syncGstr7IfUnchecked(gstin, "ScrapDMS-Auto");
        order.verify(msmeService).getMsmeDetails(gstin, false, false);
        order.verify(ruleEngine).calculateScore(updatedWithGstr7);

        // Repeat ScrapDMS lookup on already-scored vendor must not re-call external GST or GSTR-7 sync
        ApiDto.GrcResponse cached = service.calculateScore(gstin);
        assertEquals(24, cached.getGrcScore());
        verify(gstFetchService, times(1)).getGstDetails(gstin);
        verify(gstr7Service, times(1)).syncGstr7IfUnchecked(gstin, "ScrapDMS-Auto");
    }

    @Test
    void testCalculateScoreNewGstinContinuesCleanlyIfGstr7AutoSyncFails() {
        String gstin = "27FAILG7777E1Z5";
        LocalDateTime now = LocalDateTime.now();
        Gstr7Service gstr7Service = Mockito.mock(Gstr7Service.class);
        doThrow(new RuntimeException("Transient GSTR-7 timeout"))
                .when(gstr7Service).syncGstr7IfUnchecked(gstin, "ScrapDMS-Auto");

        GrcCalculationService service = new GrcCalculationService(
                gstFetchService,
                ruleEngine,
                grcScoreRepository,
                gstDetailsRepository,
                new GrcScoreConfig(),
                Mockito.mock(PanHsnConfigRepository.class),
                Mockito.mock(HsnCategoryRepository.class),
                Mockito.mock(Gstr7FilingDetailRepository.class),
                Mockito.mock(Gstr7ReviewRepository.class),
                msmeService,
                msmeDetailsRepository,
                gstr7Service
        );
        ReflectionTestUtils.setField(service, "frontendBaseUrl", "https://grc.scrapli.in");

        GstDetailsEntity details = GstDetailsEntity.builder()
                .gstin(gstin)
                .apiError(false)
                .gstStatus("Active")
                .gstr7Status("NA")
                .build();

        when(grcScoreRepository.findById(gstin))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(GrcScoreEntity.builder().gstin(gstin).score(15).calculatedAt(now).build()));
        when(gstDetailsRepository.findById(gstin))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(details))
                .thenReturn(Optional.of(details));
        when(gstFetchService.getGstDetails(gstin)).thenReturn(details);
        when(ruleEngine.calculateScore(details)).thenReturn(new BigDecimal("15"));
        when(msmeService.getMsmeDetails(gstin, false, false)).thenReturn(
                MsmeDto.MsmeDetailsResponse.builder()
                        .gstin(gstin)
                        .panNumber("FAILG7777E")
                        .msmeStatus("NO")
                        .fromDatabase(false)
                        .source("RPACPC_BV008")
                        .build()
        );

        ApiDto.GrcResponse res = service.calculateScore(gstin);

        assertEquals(15, res.getGrcScore());
        assertEquals("NO", res.getMsme().getMsmeStatus());
        verify(gstr7Service).syncGstr7IfUnchecked(gstin, "ScrapDMS-Auto");
        verify(msmeService).getMsmeDetails(gstin, false, false);
    }

    @Test
    void testGetAllDetailsWithScoresUsesLightMsmeAndGroupedGstr7Queries() {
        Gstr7FilingDetailRepository filingRepo = Mockito.mock(Gstr7FilingDetailRepository.class);
        MsmeService realMsmeService = new MsmeService(msmeDetailsRepository, Mockito.mock(com.company.grc.repository.MsmeApiLogRepository.class),
                Mockito.mock(RpacpcApiService.class), null);

        GrcCalculationService service = new GrcCalculationService(
                gstFetchService,
                ruleEngine,
                grcScoreRepository,
                gstDetailsRepository,
                new GrcScoreConfig(),
                Mockito.mock(PanHsnConfigRepository.class),
                Mockito.mock(HsnCategoryRepository.class),
                filingRepo,
                Mockito.mock(Gstr7ReviewRepository.class),
                realMsmeService,
                msmeDetailsRepository,
                Mockito.mock(Gstr7Service.class)
        );
        ReflectionTestUtils.setField(service, "frontendBaseUrl", "https://grc.scrapli.in");

        String gstin = "27LIGHT1234A1Z5";
        when(gstDetailsRepository.findAll()).thenReturn(List.of(
                GstDetailsEntity.builder().gstin(gstin).tradeName("Light Metals").panNumber("LIGHT1234A").build()
        ));
        when(grcScoreRepository.findAll()).thenReturn(List.of(
                GrcScoreEntity.builder().gstin(gstin).score(11).calculatedAt(LocalDateTime.now()).build()
        ));
        when(filingRepo.findLatestReturnPeriodsByGstin()).thenReturn(
                List.<Object[]>of(new Object[]{gstin, "2026-11"})
        );

        MsmeDetailsRepository.MsmeLightRow lightRow = Mockito.mock(MsmeDetailsRepository.MsmeLightRow.class);
        when(lightRow.getGstin()).thenReturn(gstin);
        when(lightRow.getPanNumber()).thenReturn("LIGHT1234A");
        when(lightRow.getMsmeStatus()).thenReturn("VERIFIED");
        when(lightRow.getEnterpriseName()).thenReturn("LIGHT METALS");
        when(lightRow.getRawResponseJsonLight()).thenReturn(
                "{\"udyam_full_details\":{\"udyam_registration_number\":\"UDYAM-MH-01-0000111\",\"pdf\":\"PDF_PRESENT\",\"enterprise_type\":[{\"data_year\":\"2024-25\",\"classification_year\":\"2026-27\",\"enterprise_type\":\"Micro\"}]}}"
        );
        when(msmeDetailsRepository.findAllLightRows()).thenReturn(List.of(lightRow));

        List<ApiDto.GstAppDetailsResponse> list = service.getAllDetailsWithScores();

        assertEquals(1, list.size());
        assertEquals("2026-11", list.get(0).getGstr7LastReturnPeriod());
        assertNotNull(list.get(0).getMsme());
        assertTrue(list.get(0).getMsme().isHasCertificatePdf());
        assertEquals("Micro", list.get(0).getMsme().getEnterpriseType());

        verify(filingRepo, never()).findAll();
        verify(msmeDetailsRepository, never()).findAll();
    }

    @Test
    void testInvalidGstinReturnsHttp400AndSkipsAllApis() throws Exception {
        GstFetchService realValidator = new GstFetchService(
                gstDetailsRepository,
                Mockito.mock(EmailService.class),
                Mockito.mock(DeepvueApiService.class),
                Mockito.mock(RpacpcApiService.class)
        );
        GrcCalculationService service = new GrcCalculationService(
                realValidator,
                ruleEngine,
                grcScoreRepository,
                gstDetailsRepository,
                new GrcScoreConfig(),
                Mockito.mock(PanHsnConfigRepository.class),
                Mockito.mock(HsnCategoryRepository.class),
                Mockito.mock(Gstr7FilingDetailRepository.class),
                Mockito.mock(Gstr7ReviewRepository.class),
                msmeService,
                msmeDetailsRepository
        );
        GrcController strictController = new GrcController(
                service,
                Mockito.mock(GrcRuleConfigService.class),
                realValidator,
                Mockito.mock(DirectApiUpdateService.class),
                Mockito.mock(EntityManager.class),
                Mockito.mock(JdbcTemplate.class)
        );
        MockMvc strictMvc = MockMvcBuilders.standaloneSetup(strictController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        for (String badGstin : List.of("INVALID", "00ABCDE1234F1Z5", "27ABCDE1234F0Z5")) {
            strictMvc.perform(post("/api/grc/calculate")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"gstin\":\"" + badGstin + "\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(true));
        }

        verify(msmeService, never()).getMsmeDetails(anyString(), anyBoolean(), anyBoolean());
    }
}
