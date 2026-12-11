package com.company.grc.service;

import com.company.grc.controller.GrcController;
import com.company.grc.dto.ApiDto;
import com.company.grc.dto.ClientDto;
import com.company.grc.dto.MsmeDto;
import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.entity.MsmeDetailsEntity;
import com.company.grc.repository.GstDetailsRepository;
import com.company.grc.repository.MsmeDetailsRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Unit tests verifying Direct API Update cycle-date unlock rules measured from last successful update:
 * - GSTN / GSTR-1 (10th) & GSTR-3B (21st): locked until the next 21st after last successful update
 * - GSTR-7 (11th): locked until the next 11th after last successful update
 * - MSME Status (1st April): locked until the next 1st April after last successful update
 */
public class DirectApiUpdateServiceTest {

    private static final String GSTIN = "27ABCDE1234F1Z5";
    private static final String PAN = "ABCDE1234F";

    private GstDetailsRepository gstDetailsRepository;
    private MsmeDetailsRepository msmeDetailsRepository;
    private GstFetchService gstFetchService;
    private GrcCalculationService grcCalculationService;
    private Gstr7Service gstr7Service;
    private MsmeService msmeService;
    private ClientService clientService;
    private DirectApiUpdateService directApiUpdateService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        gstDetailsRepository = Mockito.mock(GstDetailsRepository.class);
        msmeDetailsRepository = Mockito.mock(MsmeDetailsRepository.class);
        gstFetchService = Mockito.mock(GstFetchService.class);
        grcCalculationService = Mockito.mock(GrcCalculationService.class);
        gstr7Service = Mockito.mock(Gstr7Service.class);
        msmeService = Mockito.mock(MsmeService.class);
        clientService = Mockito.mock(ClientService.class);

        directApiUpdateService = new DirectApiUpdateService(
                gstDetailsRepository,
                msmeDetailsRepository,
                gstFetchService,
                grcCalculationService,
                gstr7Service,
                msmeService,
                clientService
        );

        GrcController controller = new GrcController(
                grcCalculationService,
                Mockito.mock(GrcRuleConfigService.class),
                gstFetchService,
                directApiUpdateService,
                Mockito.mock(EntityManager.class),
                Mockito.mock(JdbcTemplate.class)
        );
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private GstDetailsEntity buildFreshGst(LocalDateTime gstSync, LocalDateTime gstr7Sync) {
        return GstDetailsEntity.builder()
                .gstin(GSTIN)
                .panNumber(PAN)
                .gstStatus("Active")
                .dataSource("API")
                .apiError(false)
                .lastApiSync(gstSync)
                .gstr7LastUpdated(gstr7Sync)
                .build();
    }

    private MsmeDetailsEntity buildMsme(String gstin, String status, LocalDateTime fetchedAt) {
        return MsmeDetailsEntity.builder()
                .gstin(gstin)
                .panNumber(PAN)
                .msmeStatus(status)
                .lastFetchedAt(fetchedAt)
                .build();
    }

    @Test
    void whenAllPillarsWithinThresholds_skipsAllExternalApis() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusDays(10), now.minusDays(20));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "VERIFIED", now.minusMonths(6));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));
        when(clientService.getMappedVendorByGstin(GSTIN)).thenReturn(ClientDto.MappedVendorDto.builder().vendorGstin(GSTIN).build());

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("up_to_date", response.getStatus());
        assertEquals("skipped", response.getGstStatus());
        assertEquals("skipped", response.getGstr7Status());
        assertEquals("skipped", response.getMsmeStatus());
        verifyNoInteractions(grcCalculationService, gstr7Service, msmeService);
    }

    @Test
    void whenTimestampsAreAtCurrentCycleStarts_skipsAllExternalApisUntilNextThreshold() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 22, 12, 0);
        GstDetailsEntity gst = buildFreshGst(LocalDateTime.of(2026, 12, 21, 9, 0), LocalDateTime.of(2026, 12, 11, 9, 0));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "NO", LocalDateTime.of(2026, 6, 22, 9, 0));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("up_to_date", response.getStatus());
        assertEquals("skipped", response.getGstStatus());
        assertTrue(response.getGstMessage().contains("21 Jan 2027"));
        assertEquals("skipped", response.getGstr7Status());
        assertTrue(response.getGstr7Message().contains("11 Jan 2027"));
        assertEquals("skipped", response.getMsmeStatus());
        assertTrue(response.getMsmeMessage().contains("01 Apr 2027"));
        verifyNoInteractions(grcCalculationService, gstr7Service, msmeService);
    }

    @Test
    void whenPastAgeAndCycleDates_refreshesAllPillars() {
        LocalDateTime now = LocalDateTime.of(2027, 4, 22, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusMonths(1).minusSeconds(1), now.minusMonths(1).minusSeconds(1));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "VERIFIED", LocalDateTime.of(2026, 8, 10, 10, 0));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));
        when(grcCalculationService.refreshFromApi(List.of(GSTIN), "Admin")).thenReturn(Map.of(GSTIN, "refreshed"));
        when(gstr7Service.refreshGstr7FromApi(GSTIN, "Admin")).thenReturn(ApiDto.GstAppDetailsResponse.builder().gstin(GSTIN).build());
        when(msmeService.getMsmeDetails(GSTIN, true, true)).thenReturn(
                MsmeDto.MsmeDetailsResponse.builder().gstin(GSTIN).msmeStatus("VERIFIED").source("RPACPC_BV008").build());

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("updated", response.getStatus());
        assertEquals("updated", response.getGstStatus());
        assertEquals("updated", response.getGstr7Status());
        assertEquals("updated", response.getMsmeStatus());
        verify(grcCalculationService).refreshFromApi(List.of(GSTIN), "Admin");
        verify(gstr7Service).refreshGstr7FromApi(GSTIN, "Admin");
        verify(msmeService).getMsmeDetails(GSTIN, true, true);
    }

    @Test
    void whenGstAndGstr7OverOneMonthOn22ndButMsmeFresh_skipsOnlyMsme() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 22, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusMonths(2), now.minusMonths(1).minusDays(1));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "VERIFIED", now.minusMonths(5));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));
        when(grcCalculationService.refreshFromApi(List.of(GSTIN), "Admin")).thenReturn(Map.of(GSTIN, "refreshed"));
        when(gstr7Service.refreshGstr7FromApi(GSTIN, "Admin")).thenReturn(ApiDto.GstAppDetailsResponse.builder().gstin(GSTIN).build());

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("updated", response.getStatus());
        assertEquals("updated", response.getGstStatus());
        assertEquals("updated", response.getGstr7Status());
        assertEquals("skipped", response.getMsmeStatus());
        verify(grcCalculationService).refreshFromApi(List.of(GSTIN), "Admin");
        verify(gstr7Service).refreshGstr7FromApi(GSTIN, "Admin");
        verifyNoInteractions(msmeService);
    }

    @Test
    void whenPreviousGstSyncHadApiError_treatsGstAsDueDespiteRecentTimestamp() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusHours(1), now.minusDays(5));
        gst.setApiError(true);
        gst.setDataSource("Error");
        MsmeDetailsEntity msme = buildMsme(GSTIN, "NO", now.minusMonths(1));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));
        when(grcCalculationService.refreshFromApi(List.of(GSTIN), "Admin")).thenReturn(Map.of(GSTIN, "refreshed"));

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("updated", response.getStatus());
        assertEquals("updated", response.getGstStatus());
        assertEquals("skipped", response.getGstr7Status());
        assertEquals("skipped", response.getMsmeStatus());
        verify(grcCalculationService).refreshFromApi(List.of(GSTIN), "Admin");
        verifyNoInteractions(gstr7Service, msmeService);
    }

    @Test
    void whenMsmeIsDataUnavailable_refreshesMsmeRegardlessOfRecentTimestamp() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusDays(5), now.minusDays(5));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "DATA_UNAVAILABLE", now.minusDays(1));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));
        when(msmeService.getMsmeDetails(GSTIN, true, true)).thenReturn(
                MsmeDto.MsmeDetailsResponse.builder().gstin(GSTIN).msmeStatus("NO").source("RPACPC_BV008").build());

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("updated", response.getStatus());
        assertEquals("skipped", response.getGstStatus());
        assertEquals("skipped", response.getGstr7Status());
        assertEquals("updated", response.getMsmeStatus());
        verifyNoInteractions(grcCalculationService, gstr7Service);
        verify(msmeService).getMsmeDetails(GSTIN, true, true);
    }

    @Test
    void whenSiblingGstinWithSamePanAlreadyUpdatedMsmeRecently_skipsDuplicateCall() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusDays(3), now.minusDays(3));
        MsmeDetailsEntity staleByGstin = buildMsme(GSTIN, "VERIFIED", now.minusMonths(15));
        MsmeDetailsEntity freshByPan = buildMsme("29ABCDE1234F1Z1", "VERIFIED", now.minusMinutes(10));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(staleByGstin));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(freshByPan));

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("up_to_date", response.getStatus());
        assertEquals("skipped", response.getMsmeStatus());
        assertEquals(freshByPan.getLastFetchedAt(), response.getMsmeLastFetchedAt());
        verifyNoInteractions(msmeService);
    }

    @Test
    void whenOnePillarErrors_otherDuePillarsStillRunAndReportPartialError() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.empty());
        when(gstDetailsRepository.findByGstinNormalized(GSTIN)).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.empty());

        when(grcCalculationService.refreshFromApi(List.of(GSTIN), "Admin")).thenThrow(new RuntimeException("GST timeout"));
        when(gstr7Service.refreshGstr7FromApi(GSTIN, "Admin")).thenReturn(ApiDto.GstAppDetailsResponse.builder().gstin(GSTIN).build());
        when(msmeService.getMsmeDetails(GSTIN, true, true)).thenReturn(
                MsmeDto.MsmeDetailsResponse.builder().gstin(GSTIN).msmeStatus("VERIFIED").source("RPACPC_BV008").build());

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("partial_error", response.getStatus());
        assertEquals("error", response.getGstStatus());
        assertTrue(response.getGstMessage().contains("GST timeout"));
        assertEquals("updated", response.getGstr7Status());
        assertEquals("updated", response.getMsmeStatus());
        verify(gstr7Service).refreshGstr7FromApi(GSTIN, "Admin");
        verify(msmeService).getMsmeDetails(GSTIN, true, true);
    }

    @Test
    void whenMsmeServiceReturnsApiErrorOrBlockedLimit_marksMsmeError() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusDays(3), now.minusDays(3));
        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.empty());
        when(msmeService.getMsmeDetails(GSTIN, true, true)).thenReturn(
                MsmeDto.MsmeDetailsResponse.builder()
                        .gstin(GSTIN)
                        .source("API_ERROR")
                        .message("Upstream bv008 failure")
                        .build());

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("error", response.getStatus());
        assertEquals("skipped", response.getGstStatus());
        assertEquals("skipped", response.getGstr7Status());
        assertEquals("error", response.getMsmeStatus());
        assertEquals("Upstream bv008 failure", response.getMsmeMessage());
    }

    @Test
    void adminEndpointRequiresSuperAdminRoleHeader() throws Exception {
        mockMvc.perform(post("/api/grc/admin/direct-update/" + GSTIN)
                        .header("Role", "viewer"))
                .andExpect(status().isForbidden());

        GstDetailsEntity gst = buildFreshGst(LocalDateTime.now().minusMinutes(5), LocalDateTime.now().minusMinutes(5));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "VERIFIED", LocalDateTime.now().minusMinutes(5));
        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));

        mockMvc.perform(post("/api/grc/admin/direct-update/" + GSTIN)
                        .param("updatedBy", "Admin")
                        .header("Role", "super_admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gstin").value(GSTIN))
                .andExpect(jsonPath("$.status").value("up_to_date"));
    }

    @Test
    void whenApiSyncedVendorHasDelayCountWithoutDelayedMonths_treatsGstAsDueAfterCycleDay() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 22, 12, 0);
        GstDetailsEntity gst = buildFreshGst(LocalDateTime.of(2026, 12, 10, 10, 0), LocalDateTime.of(2026, 12, 15, 10, 0));
        gst.setDataSource("API");
        gst.setSource("RPACPC");
        gst.setDelayCountGstr1(1);
        gst.setDelayedMonthsGstr1(null);
        MsmeDetailsEntity msme = buildMsme(GSTIN, "NO", now.minusMonths(1));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));
        when(grcCalculationService.refreshFromApi(List.of(GSTIN), "Admin")).thenReturn(Map.of(GSTIN, "refreshed"));

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("updated", response.getStatus());
        assertEquals("updated", response.getGstStatus());
        assertEquals("skipped", response.getGstr7Status());
        assertEquals("skipped", response.getMsmeStatus());
        verify(grcCalculationService).refreshFromApi(List.of(GSTIN), "Admin");
        verifyNoInteractions(gstr7Service, msmeService);
    }

    @Test
    void whenManuallyEditedVendorHasDelayCountWithoutDelayedMonths_skipsGstWhenFresh() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 22, 12, 0);
        GstDetailsEntity gst = buildFreshGst(LocalDateTime.of(2026, 12, 21, 10, 0), LocalDateTime.of(2026, 12, 15, 10, 0));
        gst.setDataSource("Manual");
        gst.setSource("Manual");
        gst.setDelayCountGstr3b(1);
        gst.setDelayedMonthsGstr3b(null);
        MsmeDetailsEntity msme = buildMsme(GSTIN, "NO", now.minusMonths(1));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("up_to_date", response.getStatus());
        assertEquals("skipped", response.getGstStatus());
        verifyNoInteractions(grcCalculationService, gstr7Service, msmeService);
    }

    @Test
    void whenBeforeMonthlyCycleDays_holdsGstGstr7AndMsmeUntilNextThresholdDates() {
        LocalDateTime dec9 = LocalDateTime.of(2026, 12, 9, 12, 0);
        GstDetailsEntity gst = buildFreshGst(LocalDateTime.of(2026, 12, 5, 10, 0), LocalDateTime.of(2026, 12, 5, 10, 0));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "VERIFIED", LocalDateTime.of(2026, 5, 15, 10, 0));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));

        ApiDto.DirectApiUpdateResponse respDec9 = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", dec9);

        assertEquals("up_to_date", respDec9.getStatus());
        assertEquals("skipped", respDec9.getGstStatus());
        assertTrue(respDec9.getGstMessage().contains("21 Dec 2026"));
        assertEquals("skipped", respDec9.getGstr7Status());
        assertTrue(respDec9.getGstr7Message().contains("11 Dec 2026"));
        assertEquals("skipped", respDec9.getMsmeStatus());
        assertTrue(respDec9.getMsmeMessage().contains("01 Apr 2027"));
        verifyNoInteractions(grcCalculationService, gstr7Service, msmeService);

        // On Dec 15: GSTR-7 (11th) runs, while GST (21st) and MSME (01 Apr 2027) remain skipped
        LocalDateTime dec15 = LocalDateTime.of(2026, 12, 15, 12, 0);
        when(gstr7Service.refreshGstr7FromApi(GSTIN, "Admin")).thenReturn(ApiDto.GstAppDetailsResponse.builder().gstin(GSTIN).build());

        ApiDto.DirectApiUpdateResponse respDec15 = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", dec15);

        assertEquals("updated", respDec15.getStatus());
        assertEquals("skipped", respDec15.getGstStatus());
        assertEquals("updated", respDec15.getGstr7Status());
        assertEquals("skipped", respDec15.getMsmeStatus());
        verify(gstr7Service).refreshGstr7FromApi(GSTIN, "Admin");
        verifyNoInteractions(grcCalculationService, msmeService);
    }

    @Test
    void whenUpdatedJustBeforeCycleDay_locksUntilCycleDayThenUnlocksOn21stAnd11th() {
        GstDetailsEntity gst = buildFreshGst(
                LocalDateTime.of(2026, 12, 20, 16, 0),
                LocalDateTime.of(2026, 12, 10, 16, 0)
        );
        MsmeDetailsEntity msme = buildMsme(GSTIN, "VERIFIED", LocalDateTime.of(2026, 12, 10, 16, 0));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));

        // 10 Dec (GSTR-7 updated on 10th) -> GSTR-7 locked until 11 Dec; on 11 Dec it unlocks!
        ApiDto.DirectApiUpdateResponse respDec10 = directApiUpdateService.directUpdateVendor(
                GSTIN, "Admin", LocalDateTime.of(2026, 12, 10, 22, 0));
        assertEquals("skipped", respDec10.getGstr7Status());
        assertTrue(respDec10.getGstr7Message().contains("11 Dec 2026"));

        when(gstr7Service.refreshGstr7FromApi(GSTIN, "Admin")).thenReturn(ApiDto.GstAppDetailsResponse.builder().gstin(GSTIN).build());
        ApiDto.DirectApiUpdateResponse respDec11 = directApiUpdateService.directUpdateVendor(
                GSTIN, "Admin", LocalDateTime.of(2026, 12, 11, 9, 0));
        assertEquals("updated", respDec11.getGstr7Status());
        assertEquals("skipped", respDec11.getGstStatus());
        assertTrue(respDec11.getGstMessage().contains("21 Dec 2026"));

        // GSTR-7 already updated on 11th -> locked on 20th & 21st until 11 Jan 2027; GST updated 20th -> locked on 20th, unlocks on 21st!
        gst.setGstr7LastUpdated(LocalDateTime.of(2026, 12, 11, 9, 0));
        ApiDto.DirectApiUpdateResponse respDec20 = directApiUpdateService.directUpdateVendor(
                GSTIN, "Admin", LocalDateTime.of(2026, 12, 20, 23, 0));
        assertEquals("skipped", respDec20.getGstStatus());
        assertTrue(respDec20.getGstMessage().contains("21 Dec 2026"));
        assertEquals("skipped", respDec20.getGstr7Status());
        assertTrue(respDec20.getGstr7Message().contains("11 Jan 2027"));

        when(grcCalculationService.refreshFromApi(List.of(GSTIN), "Admin")).thenReturn(Map.of(GSTIN, "refreshed"));
        ApiDto.DirectApiUpdateResponse respDec21 = directApiUpdateService.directUpdateVendor(
                GSTIN, "Admin", LocalDateTime.of(2026, 12, 21, 9, 0));
        assertEquals("updated", respDec21.getGstStatus());
        assertEquals("skipped", respDec21.getGstr7Status());
        assertEquals("skipped", respDec21.getMsmeStatus());
        verify(grcCalculationService).refreshFromApi(List.of(GSTIN), "Admin");
    }

    @Test
    void whenMsmeUpdatedInCurrentFy_locksUntilNextApril1AndUnlocksOnApril1() {
        GstDetailsEntity gst = buildFreshGst(LocalDateTime.of(2027, 3, 25, 10, 0), LocalDateTime.of(2027, 3, 25, 10, 0));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "VERIFIED", LocalDateTime.of(2026, 12, 5, 10, 0));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));

        // 31 Mar 2027: still locked under annual 1st April rule
        LocalDateTime mar31 = LocalDateTime.of(2027, 3, 31, 23, 59);
        ApiDto.DirectApiUpdateResponse respMar31 = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", mar31);
        assertEquals("up_to_date", respMar31.getStatus());
        assertEquals("skipped", respMar31.getMsmeStatus());
        assertTrue(respMar31.getMsmeMessage().contains("01 Apr 2027"));
        verifyNoInteractions(msmeService);

        // 01 Apr 2027: annual reset unlocks MSME refresh immediately regardless of < 6 months age
        LocalDateTime apr1 = LocalDateTime.of(2027, 4, 1, 9, 0);
        when(msmeService.getMsmeDetails(GSTIN, true, true)).thenReturn(
                MsmeDto.MsmeDetailsResponse.builder().gstin(GSTIN).msmeStatus("VERIFIED").source("RPACPC_BV008").build());

        ApiDto.DirectApiUpdateResponse respApr1 = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", apr1);
        assertEquals("updated", respApr1.getStatus());
        assertEquals("skipped", respApr1.getGstStatus());
        assertEquals("skipped", respApr1.getGstr7Status());
        assertEquals("updated", respApr1.getMsmeStatus());
        verify(msmeService).getMsmeDetails(GSTIN, true, true);
    }
}
