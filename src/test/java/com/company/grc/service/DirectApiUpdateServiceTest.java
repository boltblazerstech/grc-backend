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
 * Unit tests verifying Direct API Update staleness rules:
 * - GSTN / GSTR-1 / GSTR-3B: triggered only if last successful update > 1 month ago
 * - GSTR-7: triggered only if last successful update > 1 month ago
 * - MSME Status: triggered only if last successful update > 12 months ago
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
    void whenTimestampsAreExactlyAtCutoffs_skipsAllExternalApis() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusMonths(1), now.minusMonths(1));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "NO", now.minusMonths(12));

        when(gstDetailsRepository.findById(GSTIN)).thenReturn(Optional.of(gst));
        when(msmeDetailsRepository.findByGstinIgnoreCase(GSTIN)).thenReturn(Optional.of(msme));
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc(PAN)).thenReturn(Optional.of(msme));

        ApiDto.DirectApiUpdateResponse response = directApiUpdateService.directUpdateVendor(GSTIN, "Admin", now);

        assertEquals("up_to_date", response.getStatus());
        assertEquals("skipped", response.getGstStatus());
        assertEquals("skipped", response.getGstr7Status());
        assertEquals("skipped", response.getMsmeStatus());
        verifyNoInteractions(grcCalculationService, gstr7Service, msmeService);
    }

    @Test
    void whenOneSecondPastThresholds_refreshesAllPillars() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusMonths(1).minusSeconds(1), now.minusMonths(1).minusSeconds(1));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "VERIFIED", now.minusMonths(12).minusSeconds(1));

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
    void whenGstAndGstr7OverOneMonthButMsmeFresh_skipsOnlyMsme() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusMonths(2), now.minusMonths(1).minusDays(1));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "VERIFIED", now.minusMonths(11));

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

        GstDetailsEntity gst = buildFreshGst(LocalDateTime.now().minusDays(2), LocalDateTime.now().minusDays(2));
        MsmeDetailsEntity msme = buildMsme(GSTIN, "VERIFIED", LocalDateTime.now().minusDays(2));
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
    void whenApiSyncedVendorHasDelayCountWithoutDelayedMonths_treatsGstAsDueDespiteRecentTimestamp() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusDays(5), now.minusDays(5));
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
        LocalDateTime now = LocalDateTime.of(2026, 12, 5, 12, 0);
        GstDetailsEntity gst = buildFreshGst(now.minusDays(5), now.minusDays(5));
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
}
