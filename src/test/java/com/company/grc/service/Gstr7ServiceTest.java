package com.company.grc.service;

import com.company.grc.controller.Gstr7AdminController;
import com.company.grc.dto.ApiDto;
import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.entity.PanHsnConfigEntity;
import com.company.grc.repository.GstDetailsRepository;
import com.company.grc.repository.HsnCategoryRepository;
import com.company.grc.repository.PanHsnConfigRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Unit tests verifying manual GSTR-7 compliance refresh via RPACPC bv012 (PAN -> GSTs)
 * and bv010 (GSTR-7 filings) without external network calls.
 */
public class Gstr7ServiceTest {

    private PanHsnConfigRepository panHsnConfigRepository;
    private GstDetailsRepository gstDetailsRepository;
    private HsnCategoryRepository hsnCategoryRepository;
    private RpacpcApiService rpacpcApiService;
    private GstFetchService gstFetchService;
    private Gstr7FilingService gstr7FilingService;
    private GrcCalculationService grcCalculationService;
    private Gstr7Service gstr7Service;
    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        panHsnConfigRepository = Mockito.mock(PanHsnConfigRepository.class);
        gstDetailsRepository = Mockito.mock(GstDetailsRepository.class);
        hsnCategoryRepository = Mockito.mock(HsnCategoryRepository.class);
        rpacpcApiService = Mockito.mock(RpacpcApiService.class);
        gstFetchService = new GstFetchService(
                gstDetailsRepository,
                Mockito.mock(EmailService.class),
                Mockito.mock(DeepvueApiService.class),
                rpacpcApiService
        );
        gstr7FilingService = Mockito.mock(Gstr7FilingService.class);
        grcCalculationService = Mockito.mock(GrcCalculationService.class);

        gstr7Service = new Gstr7Service(
                panHsnConfigRepository,
                gstDetailsRepository,
                hsnCategoryRepository,
                rpacpcApiService,
                gstFetchService,
                gstr7FilingService,
                grcCalculationService
        );

        Gstr7AdminController controller = new Gstr7AdminController(gstr7Service);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void testManualRefreshFindsTdsGstinAndExtractsGstr7DatesFromBv010() throws Exception {
        String vendorGstin = "03CWHPA4526J1ZT";
        String pan = "CWHPA4526J";
        String tdsGstin = "03CWHPA4526J1D2";

        GstDetailsEntity entity = GstDetailsEntity.builder()
                .gstin(vendorGstin)
                .panNumber(pan)
                .tradeName("S.S FURNISHERS")
                .build();

        when(gstDetailsRepository.findById(vendorGstin)).thenReturn(Optional.of(entity));
        when(gstDetailsRepository.save(any(GstDetailsEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(panHsnConfigRepository.findById(pan)).thenReturn(Optional.empty());
        when(panHsnConfigRepository.save(any(PanHsnConfigEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        JsonNode bv012Json = objectMapper.readTree("""
                {
                  "status": "SUCCESS",
                  "status_code": "200",
                  "error": null,
                  "data": {
                    "total_count": 3,
                    "pan_num": "CWHPA4526J",
                    "gstin_res_list": [
                      {"gstin": "03CWHPA4526J1ZT", "auth_status": "Active", "state_cd": "03"},
                      {"gstin": "03CWHPA4526J1D1", "auth_status": "Cancelled", "state_cd": "03"},
                      {"gstin": "03CWHPA4526J1D2", "auth_status": "Active", "state_cd": "03"}
                    ]
                  }
                }
                """);
        when(rpacpcApiService.fetchGstinsByPan(pan)).thenReturn(bv012Json);

        JsonNode bv010Json = objectMapper.readTree("""
                {
                  "status": "SUCCESS",
                  "data": {
                    "basicDetails": {
                      "gstin": "03CWHPA4526J1D2",
                      "registrationStatus": "Active"
                    },
                    "filingDetails": {
                      "currentYear": {
                        "filingStatus": [[
                          {"finYear": "2026-2027", "period": "November", "filingDate": "10/12/2026", "returnType": "GSTR7", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "October", "filingDate": "15/11/2026", "returnType": "GSTR7", "status": "Filed"}
                        ]]
                      }
                    }
                  }
                }
                """);
        when(rpacpcApiService.fetchGstDetails(tdsGstin)).thenReturn(bv010Json);

        ApiDto.GstAppDetailsResponse expectedResp = ApiDto.GstAppDetailsResponse.builder()
                .gstin(vendorGstin)
                .gstdNo(tdsGstin)
                .tdsApplicable(true)
                .gstr7Status("Regular with Delay")
                .grcScore(40)
                .build();
        when(grcCalculationService.getDetailsWithScore(vendorGstin)).thenReturn(expectedResp);

        ApiDto.GstAppDetailsResponse actual = gstr7Service.refreshGstr7FromApi(vendorGstin, "ScrapDMS Admin");

        assertEquals(tdsGstin, entity.getGstdNo());
        assertEquals(tdsGstin, actual.getGstdNo());
        assertTrue(actual.getTdsApplicable());

        verify(rpacpcApiService).fetchGstinsByPan(pan);
        verify(rpacpcApiService).fetchGstDetails(tdsGstin);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<GeminiService.ParsedRecord>> recordsCaptor = ArgumentCaptor.forClass(List.class);
        verify(gstr7FilingService).saveFilingDetails(eq(vendorGstin), recordsCaptor.capture());

        List<GeminiService.ParsedRecord> saved = recordsCaptor.getValue();
        assertEquals(2, saved.size());
        assertTrue(saved.stream().anyMatch(r -> "2026-11".equals(r.returnPeriod()) && "2026-12-10".equals(r.dateOfFiling())));
        assertTrue(saved.stream().anyMatch(r -> "2026-10".equals(r.returnPeriod()) && "2026-11-15".equals(r.dateOfFiling())));

        verify(grcCalculationService).recalculateStoredScore(vendorGstin, "ScrapDMS Admin");
    }

    @Test
    void testManualRefreshMarksNaAndSkipsBv010WhenNoDGstinExists() throws Exception {
        String vendorGstin = "03ARNPB1887E2ZY";
        String pan = "ARNPB1887E";

        GstDetailsEntity entity = GstDetailsEntity.builder()
                .gstin(vendorGstin)
                .panNumber(pan)
                .build();

        when(gstDetailsRepository.findById(vendorGstin)).thenReturn(Optional.of(entity));
        when(panHsnConfigRepository.findById(pan)).thenReturn(Optional.empty());
        when(panHsnConfigRepository.save(any(PanHsnConfigEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        JsonNode bv012NoD = objectMapper.readTree("""
                {
                  "status": "SUCCESS",
                  "status_code": "200",
                  "message": "Data fetch successfully",
                  "billable": "Y",
                  "error": null,
                  "data": {
                    "total_count": 2,
                    "pan_num": "ARNPB1887E",
                    "gstin_res_list": [
                      {"gstin": "03ARNPB1887E2ZY", "auth_status": "Active", "state_cd": "03"},
                      {"gstin": "03ARNPB1887E1ZZ", "auth_status": "Cancelled", "state_cd": "03"}
                    ]
                  }
                }
                """);
        when(rpacpcApiService.fetchGstinsByPan(pan)).thenReturn(bv012NoD);

        ApiDto.GstAppDetailsResponse naResp = ApiDto.GstAppDetailsResponse.builder()
                .gstin(vendorGstin)
                .gstdNo(null)
                .tdsApplicable(false)
                .gstr7Status("NA")
                .grcScore(15)
                .build();
        when(grcCalculationService.getDetailsWithScore(vendorGstin)).thenReturn(naResp);

        ApiDto.GstAppDetailsResponse actual = gstr7Service.refreshGstr7FromApi(vendorGstin, "ScrapDMS Admin");

        assertEquals("NA", actual.getGstr7Status());
        assertFalse(actual.getTdsApplicable());
        assertNull(actual.getGstdNo());

        verify(rpacpcApiService).fetchGstinsByPan(pan);
        verify(rpacpcApiService, never()).fetchGstDetails(anyString());
        verify(gstr7FilingService).clearFilingDetailsAndMarkNa(vendorGstin, null);
        verify(grcCalculationService).recalculateStoredScore(vendorGstin, "ScrapDMS Admin");
    }

    @Test
    void testRefreshEndpointRequiresSuperAdminAndHandlesMissingCredentials() throws Exception {
        mockMvc.perform(post("/api/grc/admin/gstr7/refresh/03CWHPA4526J1ZT"))
                .andExpect(status().isForbidden());

        when(gstDetailsRepository.findById("03CWHPA4526J1ZT")).thenReturn(Optional.of(
                GstDetailsEntity.builder().gstin("03CWHPA4526J1ZT").panNumber("CWHPA4526J").build()
        ));
        when(rpacpcApiService.fetchGstinsByPan("CWHPA4526J"))
                .thenThrow(new IllegalStateException("RPACPC credentials (token or secretKey) are missing."));

        mockMvc.perform(post("/api/grc/admin/gstr7/refresh/03CWHPA4526J1ZT")
                        .header("Role", "super_admin"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value("RPACPC credentials (token or secretKey) are missing."));
    }

    @Test
    void testManualRefreshSkipsPanToGstWhenGstdNoAlreadyAvailable() throws Exception {
        String vendorGstin = "03CWHPA4526J1ZT";
        String pan = "CWHPA4526J";
        String existingTdsGstin = " 03cwhpa4526j1d2 ";
        String normalizedTdsGstin = "03CWHPA4526J1D2";

        GstDetailsEntity entity = GstDetailsEntity.builder()
                .gstin(vendorGstin)
                .panNumber(pan)
                .gstdNo(existingTdsGstin)
                .tradeName("S.S FURNISHERS")
                .build();

        when(gstDetailsRepository.findById(vendorGstin)).thenReturn(Optional.of(entity));
        when(gstDetailsRepository.save(any(GstDetailsEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        when(panHsnConfigRepository.findById(pan)).thenReturn(Optional.of(
                PanHsnConfigEntity.builder().pan(pan).isApplicable(true).build()
        ));

        JsonNode bv010Json = objectMapper.readTree("""
                {
                  "status": "SUCCESS",
                  "data": {
                    "basicDetails": {
                      "gstin": "03CWHPA4526J1D2",
                      "registrationStatus": "Active"
                    },
                    "filingDetails": {
                      "currentYear": {
                        "filingStatus": [[
                          {"finYear": "2026-2027", "period": "October", "filingDate": "10/11/2026", "returnType": "GSTR7", "status": "Filed"}
                        ]]
                      }
                    }
                  }
                }
                """);
        when(rpacpcApiService.fetchGstDetails(normalizedTdsGstin)).thenReturn(bv010Json);

        ApiDto.GstAppDetailsResponse expectedResp = ApiDto.GstAppDetailsResponse.builder()
                .gstin(vendorGstin)
                .gstdNo(normalizedTdsGstin)
                .tdsApplicable(true)
                .gstr7Status("Regular without delay")
                .grcScore(20)
                .build();
        when(grcCalculationService.getDetailsWithScore(vendorGstin)).thenReturn(expectedResp);

        ApiDto.GstAppDetailsResponse actual = gstr7Service.refreshGstr7FromApi(vendorGstin, "ScrapDMS Admin");

        assertEquals(normalizedTdsGstin, actual.getGstdNo());
        assertEquals(normalizedTdsGstin, entity.getGstdNo());
        verify(rpacpcApiService, never()).fetchGstinsByPan(anyString());
        verify(rpacpcApiService).fetchGstDetails(normalizedTdsGstin);
        verify(gstr7FilingService).saveFilingDetails(eq(vendorGstin), anyList());
        verify(grcCalculationService).recalculateStoredScore(vendorGstin, "ScrapDMS Admin");
    }

    @Test
    void testManualRefreshCallsPanToGstWhenStoredGstdNoIsPlaceholder() throws Exception {
        String vendorGstin = "03ARNPB1887E2ZY";
        String pan = "ARNPB1887E";

        GstDetailsEntity entity = GstDetailsEntity.builder()
                .gstin(vendorGstin)
                .panNumber(pan)
                .gstdNo("NA")
                .build();

        when(gstDetailsRepository.findById(vendorGstin)).thenReturn(Optional.of(entity));
        when(panHsnConfigRepository.findById(pan)).thenReturn(Optional.empty());
        when(panHsnConfigRepository.save(any(PanHsnConfigEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        JsonNode bv012NoD = objectMapper.readTree("""
                {
                  "status": "SUCCESS",
                  "data": {
                    "gstin_res_list": [
                      {"gstin": "03ARNPB1887E2ZY", "auth_status": "Active", "state_cd": "03"}
                    ]
                  }
                }
                """);
        when(rpacpcApiService.fetchGstinsByPan(pan)).thenReturn(bv012NoD);
        when(grcCalculationService.getDetailsWithScore(vendorGstin)).thenReturn(
                ApiDto.GstAppDetailsResponse.builder().gstin(vendorGstin).gstr7Status("NA").tdsApplicable(false).build()
        );

        gstr7Service.refreshGstr7FromApi(vendorGstin, "ScrapDMS Admin");

        verify(rpacpcApiService).fetchGstinsByPan(pan);
        verify(rpacpcApiService, never()).fetchGstDetails(anyString());
        verify(gstr7FilingService).clearFilingDetailsAndMarkNa(vendorGstin, null);
    }
}
