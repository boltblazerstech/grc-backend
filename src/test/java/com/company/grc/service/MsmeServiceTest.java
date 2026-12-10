package com.company.grc.service;

import com.company.grc.controller.MsmeController;
import com.company.grc.dto.MsmeDto;
import com.company.grc.dto.RpacpcMsmeDto;
import com.company.grc.entity.MsmeApiLogEntity;
import com.company.grc.entity.MsmeDetailsEntity;
import com.company.grc.repository.MsmeApiLogRepository;
import com.company.grc.repository.MsmeDetailsRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Purely mocked unit & MockMvc tests for RPACPC bv008 PAN-to-MSME integration.
 * Guarantees ₹0 external API spend during verification.
 */
public class MsmeServiceTest {

    private MsmeDetailsRepository msmeDetailsRepository;
    private MsmeApiLogRepository msmeApiLogRepository;
    private RpacpcApiService rpacpcApiService;
    private MsmeService msmeService;
    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        msmeDetailsRepository = Mockito.mock(MsmeDetailsRepository.class);
        msmeApiLogRepository = Mockito.mock(MsmeApiLogRepository.class);
        rpacpcApiService = Mockito.mock(RpacpcApiService.class);

        PlatformTransactionManager noopTxManager = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
            }

            @Override
            public void rollback(TransactionStatus status) {
            }
        };

        msmeService = new MsmeService(msmeDetailsRepository, msmeApiLogRepository, rpacpcApiService, noopTxManager);
        mockMvc = MockMvcBuilders.standaloneSetup(new MsmeController(msmeService)).build();

        when(rpacpcApiService.hasCredentials()).thenReturn(true);
        when(msmeDetailsRepository.save(any(MsmeDetailsEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void testDatabaseFirstReturnsZeroCostWithoutCallingRpacpc() {
        MsmeDetailsEntity cached = MsmeDetailsEntity.builder()
                .panNumber("ABCDE1234F")
                .gstin(null)
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-MH-01-0001234")
                .enterpriseName("SYNTHETIC TECH LLP")
                .enterpriseType("Small")
                .organizationType("Limited Liability Partnership")
                .majorActivity("Services")
                .dateOfUdyamRegistration("12/05/2021")
                .state("MAHARASHTRA")
                .district("MUMBAI")
                .pincode("400001")
                .rawResponseJson("{\"status\":\"SUCCESS\",\"data\":{\"date_of_incorporation\":\"01/04/2018\",\"social_category\":\"General\"}}")
                .lastFetchedAt(LocalDateTime.now())
                .build();

        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("ABCDE1234F"))
                .thenReturn(Optional.of(cached));
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(3L);

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeDetailsByPan("abcde1234f", false, false);

        assertTrue(res.isFromDatabase());
        assertEquals("DATABASE", res.getSource());
        assertEquals("ABCDE1234F", res.getPanNumber());
        assertNull(res.getGstin());
        assertEquals("UDYAM-MH-01-0001234", res.getUdyamNumber());
        assertEquals("01/04/2018", res.getDateOfIncorporation());
        assertEquals("General", res.getSocialCategory());
        assertEquals(47L, res.getDailyAutoQuotaRemaining());
        verify(rpacpcApiService, never()).fetchMsmeByPan(anyString());
    }

    @Test
    void testRpacpcBv008FetchSavesAndMapsAllFields() throws Exception {
        String samplePayload = """
                {
                  "status": "SUCCESS",
                  "data": {
                    "udyam_details": {
                      "udyam_registration_number": "UDYAM-KA-02-0098765",
                      "enterprise_name": "ACME PRECISION WORKS",
                      "organisation_type": "Private Limited Company",
                      "enterprise_type": [{"enterprise_type": "Micro", "data_year": "2024-25"}],
                      "major_activity": "Manufacturing",
                      "date_of_incorporation": "10/01/2019",
                      "date_of_commencement": "15/02/2019",
                      "registration_date": "20/08/2020",
                      "social_category": "General",
                      "dic": "BENGALURU URBAN",
                      "msme_di": "BENGALURU",
                      "mobile": "98******10",
                      "email": "co***@example.com",
                      "official_address": {
                        "state": "KARNATAKA",
                        "district": "BENGALURU URBAN",
                        "pin_code": "560001"
                      }
                    }
                  }
                }
                """;
        JsonNode jsonNode = objectMapper.readTree(samplePayload);

        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("ABCDE1234F"))
                .thenReturn(Optional.empty());
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(12L);
        when(rpacpcApiService.fetchMsmeByPan("ABCDE1234F")).thenReturn(jsonNode);

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeDetailsByPan("ABCDE1234F", false, false);

        assertFalse(res.isFromDatabase());
        assertEquals("RPACPC_BV008", res.getSource());
        assertEquals("VERIFIED", res.getMsmeStatus());
        assertEquals(37L, res.getDailyAutoQuotaRemaining());
        assertEquals("UDYAM-KA-02-0098765", res.getUdyamNumber());
        assertEquals("ACME PRECISION WORKS", res.getEnterpriseName());
        assertEquals("Micro", res.getEnterpriseType());
        assertEquals("Private Limited Company", res.getOrganizationType());
        assertEquals("Manufacturing", res.getMajorActivity());
        assertEquals("10/01/2019", res.getDateOfIncorporation());
        assertEquals("15/02/2019", res.getDateOfCommencement());
        assertEquals("20/08/2020", res.getDateOfUdyamRegistration());
        assertEquals("General", res.getSocialCategory());
        assertEquals("BENGALURU URBAN", res.getDic());
        assertEquals("BENGALURU", res.getMsmeDi());
        assertEquals("KARNATAKA", res.getState());
        assertEquals("BENGALURU URBAN", res.getDistrict());
        assertEquals("560001", res.getPincode());
        assertEquals("98******10", res.getMobile());
        assertEquals("co***@example.com", res.getEmail());

        ArgumentCaptor<MsmeDetailsEntity> entityCaptor = ArgumentCaptor.forClass(MsmeDetailsEntity.class);
        verify(msmeDetailsRepository).save(entityCaptor.capture());
        assertNull(entityCaptor.getValue().getGstin());
        assertNotNull(entityCaptor.getValue().getRawResponseJson());

        ArgumentCaptor<MsmeApiLogEntity> logCaptor = ArgumentCaptor.forClass(MsmeApiLogEntity.class);
        verify(msmeApiLogRepository).save(logCaptor.capture());
        assertEquals("SUCCESS", logCaptor.getValue().getStatus());
        assertEquals("AUTO", logCaptor.getValue().getCallType());
        verify(msmeApiLogRepository).deleteByCallDateBefore(LocalDate.now().minusDays(60));
    }

    @Test
    void testNegativeCachingWhenNoUdyamRecord() throws Exception {
        JsonNode noRecordJson = objectMapper.readTree("{\"status\":\"SUCCESS\",\"message\":\"No Udyam record found for given PAN\"}");

        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("ZZZZZ9999Z"))
                .thenReturn(Optional.empty());
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(0L);
        when(rpacpcApiService.fetchMsmeByPan("ZZZZZ9999Z")).thenReturn(noRecordJson);

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeDetailsByPan("ZZZZZ9999Z", false, false);

        assertEquals("NO", res.getMsmeStatus());
        assertEquals("RPACPC_BV008", res.getSource());
        verify(msmeDetailsRepository).save(argThat(e -> "NO".equals(e.getMsmeStatus())));
        verify(msmeApiLogRepository).save(argThat(l -> "NO_RECORD".equals(l.getStatus())));
    }

    @Test
    void testTransientApiFailureDoesNotPoisonDatabaseWithFakeNo() {
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("ABCDE1234F"))
                .thenReturn(Optional.empty());
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(1L);
        when(rpacpcApiService.fetchMsmeByPan("ABCDE1234F"))
                .thenThrow(new RuntimeException("RPACPC authentication failed (UNAUTHORISED)"));

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeDetailsByPan("ABCDE1234F", false, false);

        assertEquals("API_ERROR", res.getSource());
        assertEquals("DATA_UNAVAILABLE", res.getMsmeStatus());
        verify(msmeDetailsRepository, never()).save(any());
        verify(msmeApiLogRepository).save(argThat(l -> "FAILED".equals(l.getStatus()) && l.getHttpStatus() == 502));
    }

    @Test
    void testMissingCredentialsLogsNotConfiguredWithoutBurningQuota() {
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("ABCDE1234F"))
                .thenReturn(Optional.empty());
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(46L);
        when(rpacpcApiService.hasCredentials()).thenReturn(false);

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeDetailsByPan("ABCDE1234F", false, false);

        assertEquals("API_ERROR", res.getSource());
        assertEquals("DATA_UNAVAILABLE", res.getMsmeStatus());
        assertEquals(4L, res.getDailyAutoQuotaRemaining());
        verify(rpacpcApiService, never()).fetchMsmeByPan(anyString());
        verify(msmeDetailsRepository, never()).save(any());
        verify(msmeApiLogRepository).save(argThat(l -> "NOT_CONFIGURED".equals(l.getStatus()) && l.getHttpStatus() == 503));
    }

    @Test
    void testDailyAutoLimit50BlocksHit51WithoutExternalCall() {
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("ABCDE1234F"))
                .thenReturn(Optional.empty());
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(50L);

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeDetailsByPan("ABCDE1234F", false, false);

        assertEquals("BLOCKED_LIMIT", res.getSource());
        assertEquals("DATA_UNAVAILABLE", res.getMsmeStatus());
        assertEquals(0L, res.getDailyAutoQuotaRemaining());
        verify(rpacpcApiService, never()).fetchMsmeByPan(anyString());
        verify(msmeDetailsRepository, never()).save(any());
        verify(msmeApiLogRepository).save(argThat(l -> "LIMIT_REACHED".equals(l.getStatus()) && l.getHttpStatus() == 429));
    }

    @Test
    void testControllerPanEndpointsAndErrorStatusesViaMockMvc() throws Exception {
        mockMvc.perform(get("/api/v1/msme/pan/BADPAN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Bad Request"));

        mockMvc.perform(post("/api/v1/msme/pan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());

        MsmeDetailsEntity cached = MsmeDetailsEntity.builder()
                .panNumber("ABCDE1234F")
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-DL-01-0000001")
                .enterpriseName("MOCK ENTERPRISE")
                .build();
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("ABCDE1234F"))
                .thenReturn(Optional.of(cached));

        mockMvc.perform(post("/api/v1/msme/pan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"pan_number\":\"ABCDE1234F\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.panNumber").value("ABCDE1234F"))
                .andExpect(jsonPath("$.udyamNumber").value("UDYAM-DL-01-0000001"))
                .andExpect(jsonPath("$.fromDatabase").value(true));

        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("LMNOP1234Q"))
                .thenReturn(Optional.empty());
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(50L);

        mockMvc.perform(get("/api/v1/msme/pan/LMNOP1234Q"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.source").value("BLOCKED_LIMIT"));

        verify(rpacpcApiService, never()).fetchMsmeByPan(anyString());
    }

    @Test
    void testManualRefreshBypassesDailyCapAndSupportsDbFirst() throws Exception {
        String gstin = "09AAGFU3887M1Z4";
        String pan = "AAGFU3887M";
        MsmeDetailsEntity cached = MsmeDetailsEntity.builder()
                .gstin(gstin)
                .panNumber(pan)
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-UP-01-0009999")
                .build();
        when(msmeDetailsRepository.findByGstinIgnoreCase(gstin)).thenReturn(Optional.of(cached));
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(50L);

        // forceRefresh=false returns DB record at zero cost even when auto cap is reached
        mockMvc.perform(post("/api/v1/msme/refresh/" + gstin)
                        .param("forceRefresh", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fromDatabase").value(true))
                .andExpect(jsonPath("$.udyamNumber").value("UDYAM-UP-01-0009999"));
        verify(rpacpcApiService, never()).fetchMsmeByPan(anyString());

        // When missing from DB, manual refresh still bypasses 50/day auto cap
        String uncachedGstin = "27ZZZZZ9999Z1Z5";
        when(msmeDetailsRepository.findByGstinIgnoreCase(uncachedGstin)).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("ZZZZZ9999Z"))
                .thenReturn(Optional.empty());
        JsonNode okJson = objectMapper.readTree("{\"status\":\"SUCCESS\",\"data\":{\"udyam_registration_number\":\"UDYAM-MH-01-1234567\",\"enterprise_name\":\"MANUAL TEST\"}}");
        when(rpacpcApiService.fetchMsmeByPan("ZZZZZ9999Z")).thenReturn(okJson);

        mockMvc.perform(post("/api/v1/msme/refresh/" + uncachedGstin)
                        .param("forceRefresh", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.msmeStatus").value("VERIFIED"))
                .andExpect(jsonPath("$.source").value("RPACPC_BV008"));
        verify(msmeApiLogRepository).save(argThat(l -> "MANUAL".equals(l.getCallType()) && "SUCCESS".equals(l.getStatus())));
    }

    @Test
    void testQuotaResetEndpointResetsAutoUsageTo50() throws Exception {
        when(msmeApiLogRepository.resetAutoQuotaForDate(eq(LocalDate.now()), anyCollection())).thenReturn(50);
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(0L);
        when(msmeApiLogRepository.countByCallDateAndCallType(any(), eq("MANUAL"))).thenReturn(0L);

        mockMvc.perform(post("/api/v1/msme/quota/reset"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyAutoLimit").value(50))
                .andExpect(jsonPath("$.todayAutoCalls").value(0))
                .andExpect(jsonPath("$.todayRemainingAutoQuota").value(50));

        verify(msmeApiLogRepository).resetAutoQuotaForDate(eq(LocalDate.now()), anyCollection());
    }

    @Test
    void testGetMsmeFromDatabaseOnlyNeverCallsRpacpcEvenWhenMissing() {
        String gstin = "27OLDER0000A1Z5";
        when(msmeDetailsRepository.findByGstinIgnoreCase(gstin)).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("OLDER0000A"))
                .thenReturn(Optional.empty());
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(50L);

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeFromDatabaseOnly(gstin);

        assertFalse(res.isFromDatabase());
        assertEquals("DATABASE", res.getSource());
        assertEquals("DATA_UNAVAILABLE", res.getMsmeStatus());
        verify(rpacpcApiService, never()).fetchMsmeByPan(anyString());
        verify(msmeApiLogRepository, never()).save(any());
    }

    @Test
    void testRpacpcRequestPayloadSerializationMatchesSpec() throws Exception {
        RpacpcMsmeDto.RequestPayload payload = RpacpcMsmeDto.RequestPayload.builder()
                .request_id("req-synthetic-1")
                .pan_number("ABCDE1234F")
                .build();

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(payload));
        assertEquals("req-synthetic-1", json.get("request_id").asText());
        assertEquals("Y", json.get("consent").asText());
        assertEquals("I hear by declare my consent agreement for fetching my information via RPACPC API",
                json.get("consent_text").asText());
        assertEquals("ABCDE1234F", json.get("pan_number").asText());
        assertTrue(json.get("get_all").asBoolean());
        assertTrue(json.get("is_printable").asBoolean());
    }

    @Test
    void testRpacpcBv008UdyamFullDetailsMapsAllFieldsAndLatestEnterpriseType() throws Exception {
        String rpacpcFullPayload = """
                {
                  "pan_number": "AABCJ0355R",
                  "msme_status": "YES",
                  "udyam_number": "UDYAM-UP-43-0069567",
                  "message": "Data fetched successfully",
                  "udyam_full_details": {
                    "udyam_registration_number": "UDYAM-UP-43-0069567",
                    "name_of_enterprise": "M/S J K CEMENT LIMITED",
                    "organisation_type": "Proprietary",
                    "major_activity": "Manufacturing",
                    "gender": "Male",
                    "social_category": "General",
                    "date_of_incorporation": "06/07/2023",
                    "date_of_commencement_of_production/business": "06/07/2023",
                    "official_address_of_enterprise": {
                      "flat/door/block_no.": "29/1",
                      "name_of_premises/_building": "KAMLA TOWER",
                      "village/town": "NA",
                      "block": "NA",
                      "road/street/lane": "DWARIKADHEESH ROAD",
                      "city": "KANPUR NAGAR",
                      "state": "UTTAR PRADESH",
                      "district": "KANPUR NAGAR",
                      "pin": "208001",
                      "mobile": "98*****526",
                      "email": "shambhu.singh@jkcement.com"
                    },
                    "unit/plant_locations_details": [
                      {
                        "sn": "1",
                        "unit_name": "M/S J K CEMENT LIMITED",
                        "city": "KANPUR NAGAR",
                        "pin": "208001",
                        "state": "UTTAR PRADESH",
                        "district": "KANPUR NAGAR"
                      }
                    ],
                    "enterprise_type": [
                      {"sno.": "1", "data_year": "2024-25", "classification_year": "2026-27", "enterprise_type": "Not An MSME", "classification_date": "23/04/2026"},
                      {"sno.": "2", "data_year": "2023-24", "classification_year": "2025-26", "enterprise_type": "Not An MSME", "classification_date": "01/04/2025"},
                      {"sno.": "3", "data_year": "2022-23", "classification_year": "2024-25", "enterprise_type": "Not An MSME", "classification_date": "27/04/2024"},
                      {"sno.": "4", "data_year": "2021-22", "classification_year": "2023-24", "enterprise_type": "Micro", "classification_date": "07/07/2023"}
                    ],
                    "dic": "KANPUR NAGAR",
                    "msme-dfo": "KANPUR",
                    "date_of_udyam_registration": "07/07/2023",
                    "pdf": "JVBERi0xLjQgc3ludGhldGljLXBkZg=="
                  }
                }
                """;
        JsonNode jsonNode = objectMapper.readTree(rpacpcFullPayload);

        when(msmeDetailsRepository.findByGstinIgnoreCase("20AABCJ0355R1ZL")).thenReturn(Optional.empty());
        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("AABCJ0355R"))
                .thenReturn(Optional.empty());
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(2L);
        when(rpacpcApiService.fetchMsmeByPan("AABCJ0355R")).thenReturn(jsonNode);

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeDetails("20AABCJ0355R1ZL", false, false);

        assertFalse(res.isFromDatabase());
        assertEquals("RPACPC_BV008", res.getSource());
        assertEquals("VERIFIED", res.getMsmeStatus());
        assertEquals("20AABCJ0355R1ZL", res.getGstin());
        assertEquals("AABCJ0355R", res.getPanNumber());
        assertEquals("UDYAM-UP-43-0069567", res.getUdyamNumber());
        assertEquals("M/S J K CEMENT LIMITED", res.getEnterpriseName());
        assertEquals("Not An MSME", res.getEnterpriseType());
        assertEquals("2026-27", res.getClassificationYear());
        assertEquals("Not An MSME", res.getLastYearEnterpriseType());
        assertEquals("2025-26", res.getLastYearClassificationYear());
        assertEquals("2023-24", res.getLastYearDataYear());
        assertEquals("Proprietary", res.getOrganizationType());
        assertEquals("Manufacturing", res.getMajorActivity());
        assertEquals("06/07/2023", res.getDateOfIncorporation());
        assertEquals("06/07/2023", res.getDateOfCommencement());
        assertEquals("07/07/2023", res.getDateOfUdyamRegistration());
        assertEquals("General", res.getSocialCategory());
        assertEquals("KANPUR NAGAR", res.getDic());
        assertEquals("KANPUR", res.getMsmeDi());
        assertEquals("UTTAR PRADESH", res.getState());
        assertEquals("KANPUR NAGAR", res.getDistrict());
        assertEquals("208001", res.getPincode());
        assertEquals("98*****526", res.getMobile());
        assertEquals("shambhu.singh@jkcement.com", res.getEmail());
        assertEquals(47L, res.getDailyAutoQuotaRemaining());
    }

    @Test
    void testLegacyPartialRpacpcRecordAutoUpgradesWhenFullDetailsNowFetched() throws Exception {
        String partialLegacyJson = "{\"pan_number\":\"AABCJ0355R\",\"msme_status\":\"YES\",\"udyam_number\":\"UDYAM-UP-43-0069567\",\"message\":\"Data fetched successfully\"}";
        MsmeDetailsEntity legacyPartial = MsmeDetailsEntity.builder()
                .gstin("20AABCJ0355R1ZL")
                .panNumber("AABCJ0355R")
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-UP-43-0069567")
                .rawResponseJson(partialLegacyJson)
                .isManual(false)
                .build();

        String refreshedFullJson = """
                {
                  "pan_number": "AABCJ0355R",
                  "msme_status": "YES",
                  "udyam_number": "UDYAM-UP-43-0069567",
                  "message": "Data fetched successfully",
                  "udyam_full_details": {
                    "udyam_registration_number": "UDYAM-UP-43-0069567",
                    "name_of_enterprise": "M/S J K CEMENT LIMITED",
                    "organisation_type": "Proprietary",
                    "major_activity": "Manufacturing",
                    "date_of_udyam_registration": "07/07/2023",
                    "dic": "KANPUR NAGAR",
                    "msme-dfo": "KANPUR",
                    "enterprise_type": [
                      {"sno.": "1", "data_year": "2024-25", "classification_year": "2026-27", "enterprise_type": "Not An MSME"}
                    ],
                    "official_address_of_enterprise": {
                      "state": "UTTAR PRADESH",
                      "district": "KANPUR NAGAR",
                      "pin": "208001"
                    }
                  }
                }
                """;

        when(msmeDetailsRepository.findByGstinIgnoreCase("20AABCJ0355R1ZL")).thenReturn(Optional.of(legacyPartial));
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(1L);
        when(rpacpcApiService.fetchMsmeByPan("AABCJ0355R")).thenReturn(objectMapper.readTree(refreshedFullJson));

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeDetails("20AABCJ0355R1ZL", false, false);

        assertFalse(res.isFromDatabase());
        assertEquals("RPACPC_BV008", res.getSource());
        assertEquals("M/S J K CEMENT LIMITED", res.getEnterpriseName());
        assertEquals("Not An MSME", res.getEnterpriseType());
        assertEquals("KANPUR", res.getMsmeDi());
        verify(rpacpcApiService).fetchMsmeByPan("AABCJ0355R");
    }

    @Test
    void testRpacpcMsmeStatusNoWithoutTopLevelStatusCachesAsNo() throws Exception {
        JsonNode noMsmeJson = objectMapper.readTree(
                "{\"pan_number\":\"ZZZZZ9999Z\",\"msme_status\":\"NO\",\"udyam_number\":null,\"message\":\"Data fetched successfully\"}");

        when(msmeDetailsRepository.findFirstByPanNumberIgnoreCaseOrderByLastFetchedAtDesc("ZZZZZ9999Z"))
                .thenReturn(Optional.empty());
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(0L);
        when(rpacpcApiService.fetchMsmeByPan("ZZZZZ9999Z")).thenReturn(noMsmeJson);

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeDetailsByPan("ZZZZZ9999Z", false, false);

        assertEquals("NO", res.getMsmeStatus());
        assertEquals("RPACPC_BV008", res.getSource());
        verify(msmeDetailsRepository).save(argThat(e -> "NO".equals(e.getMsmeStatus())));
        verify(msmeApiLogRepository).save(argThat(l -> "NO_RECORD".equals(l.getStatus())));
    }

    @Test
    void testLastYearEnterpriseTypeExtractedFromUnsortedHistoryAndCachedRawJson() throws Exception {
        String rawJson = """
                {
                  "pan_number": "AABCS1234D",
                  "msme_status": "YES",
                  "udyam_number": "UDYAM-DL-06-0024762",
                  "message": "Data fetched successfully",
                  "udyam_full_details": {
                    "udyam_registration_number": "UDYAM-DL-06-0024762",
                    "name_of_enterprise": "DELHI STEEL WORKS",
                    "date_of_udyam_registration": "23/08/2021",
                    "enterprise_type": [
                      {"sno.": "4", "data_year": "2022-23", "classification_year": "2024-25", "enterprise_type": "Micro", "classification_date": "05/04/2024"},
                      {"sno.": "2", "data_year": "2024-25", "classification_year": "2026-27", "enterprise_type": "Small", "classification_date": "18/05/2026"},
                      {"sno.": "3", "data_year": "2023-24", "classification_year": "2025-26", "enterprise_type": "Micro", "classification_date": "01/04/2025"},
                      {"sno.": "1", "data_year": "2024-25", "classification_year": "2026-27", "enterprise_type": "Micro", "classification_date": "02/04/2026"}
                    ]
                  }
                }
                """;

        MsmeDetailsEntity stored = MsmeDetailsEntity.builder()
                .gstin("07AABCS1234D1Z1")
                .panNumber("AABCS1234D")
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-DL-06-0024762")
                .enterpriseName("DELHI STEEL WORKS")
                .enterpriseType("Small")
                .dateOfUdyamRegistration("23/08/2021")
                .rawResponseJson(rawJson)
                .build();

        when(msmeDetailsRepository.findByGstinIgnoreCase("07AABCS1234D1Z1")).thenReturn(Optional.of(stored));
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(0L);

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeFromDatabaseOnly("07AABCS1234D1Z1");

        assertTrue(res.isFromDatabase());
        assertEquals("Small", res.getEnterpriseType());
        assertEquals("2026-27", res.getClassificationYear());
        assertEquals("Micro", res.getLastYearEnterpriseType());
        assertEquals("2025-26", res.getLastYearClassificationYear());
        assertEquals("2023-24", res.getLastYearDataYear());
        verifyNoInteractions(rpacpcApiService);
    }

    @Test
    void testGetCertificatePdfBytesAndControllerEndpoint() throws Exception {
        byte[] samplePdfBytes = "%PDF-1.4 synthetic-udyam-certificate".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String base64Pdf = java.util.Base64.getEncoder().encodeToString(samplePdfBytes);
        String rawJson = """
                {
                  "pan_number": "AABCS1234D",
                  "msme_status": "YES",
                  "udyam_number": "UDYAM-DL-06-0024762",
                  "udyam_full_details": {
                    "udyam_registration_number": "UDYAM-DL-06-0024762",
                    "name_of_enterprise": "DELHI STEEL WORKS",
                    "pdf": "%s"
                  }
                }
                """.formatted(base64Pdf);

        MsmeDetailsEntity stored = MsmeDetailsEntity.builder()
                .gstin("07AABCS1234D1Z1")
                .panNumber("AABCS1234D")
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-DL-06-0024762")
                .enterpriseName("DELHI STEEL WORKS")
                .rawResponseJson(rawJson)
                .build();

        when(msmeDetailsRepository.findByGstinIgnoreCase("07AABCS1234D1Z1")).thenReturn(Optional.of(stored));
        when(msmeDetailsRepository.findByGstinIgnoreCase("07ZZZZZ0000Z1Z9")).thenReturn(Optional.empty());
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(0L);

        MsmeDto.MsmeDetailsResponse dto = msmeService.getMsmeFromDatabaseOnly("07AABCS1234D1Z1");
        assertTrue(dto.isHasCertificatePdf());

        Optional<byte[]> pdfOpt = msmeService.getCertificatePdfBytes("07AABCS1234D1Z1");
        assertTrue(pdfOpt.isPresent());
        assertArrayEquals(samplePdfBytes, pdfOpt.get());

        mockMvc.perform(get("/api/v1/msme/07AABCS1234D1Z1/certificate-pdf"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(content().bytes(samplePdfBytes));

        mockMvc.perform(get("/api/v1/msme/07ZZZZZ0000Z1Z9/certificate-pdf"))
                .andExpect(status().isNotFound());

        verifyNoInteractions(rpacpcApiService);
    }

    @Test
    void testEnterpriseClassificationHistoryAndNicActivityCodesExtracted() {
        String rawJson = """
                {
                  "pan_number": "AABCJ0355R",
                  "msme_status": "YES",
                  "udyam_number": "UDYAM-UP-43-0069567",
                  "udyam_full_details": {
                    "udyam_registration_number": "UDYAM-UP-43-0069567",
                    "name_of_enterprise": "M/S J K CEMENT LIMITED",
                    "enterprise_type": [
                      {"classification_year": "2020-21", "data_year": "2018-19", "enterprise_type": "Small"},
                      {"classification_year": "2026-27", "data_year": "2024-25", "enterprise_type": "Not An MSME"},
                      {"classification_year": "2025-26", "data_year": "2023-24", "enterprise_type": "Not An MSME"},
                      {"classification_year": "2024-25", "data_year": "2022-23", "enterprise_type": "Not An MSME"},
                      {"classification_year": "2023-24", "data_year": "2021-22", "enterprise_type": "Micro"},
                      {"classification_year": "2022-23", "data_year": "2020-21", "enterprise_type": "Micro"},
                      {"classification_year": "2021-22", "data_year": "2019-20", "enterprise_type": "Micro"}
                    ],
                    "national_industry_classification_code": [
                      {
                        "sno.": "1",
                        "nic_2_digit": "23 - Manufacture of other non-metallic mineral products",
                        "nic_4_digit": "2394 - Manufacture of cement, lime and plaster",
                        "nic_5_digit": "23943 - Manufacture of asbestos cement",
                        "activity": "Manufacturing",
                        "date": "07/07/2023"
                      },
                      {
                        "sno.": "2",
                        "nic_2_digit": "46 - Wholesale trade",
                        "nic_4_digit": "4663 - Wholesale of construction materials",
                        "nic_5_digit": "46632 - Wholesale of cement",
                        "activity": "Trading"
                      }
                    ]
                  }
                }
                """;

        MsmeDetailsEntity stored = MsmeDetailsEntity.builder()
                .gstin("20AABCJ0355R1ZL")
                .panNumber("AABCJ0355R")
                .msmeStatus("VERIFIED")
                .udyamNumber("UDYAM-UP-43-0069567")
                .enterpriseName("M/S J K CEMENT LIMITED")
                .rawResponseJson(rawJson)
                .build();

        when(msmeDetailsRepository.findByGstinIgnoreCase("20AABCJ0355R1ZL")).thenReturn(Optional.of(stored));
        when(msmeApiLogRepository.countByCallDateAndCallTypeAndStatusNotIn(any(), eq("AUTO"), anyCollection()))
                .thenReturn(0L);

        MsmeDto.MsmeDetailsResponse res = msmeService.getMsmeFromDatabaseOnly("20AABCJ0355R1ZL");

        assertNotNull(res.getEnterpriseClassificationHistory());
        assertEquals(6, res.getEnterpriseClassificationHistory().size());
        assertEquals("2026-27: Not An MSME", res.getEnterpriseClassificationHistory().get(0));
        assertEquals("2023-24: Micro", res.getEnterpriseClassificationHistory().get(3));
        assertEquals("2021-22: Micro", res.getEnterpriseClassificationHistory().get(5));

        assertNotNull(res.getNicBusinessActivityCodes());
        assertEquals(2, res.getNicBusinessActivityCodes().size());
        assertTrue(res.getNicBusinessActivityCodes().get(0).contains("23943 - Manufacture of asbestos cement"));
        assertTrue(res.getNicBusinessActivityCodes().get(0).contains("(Manufacturing)"));
        assertTrue(res.getNicBusinessActivityCodes().get(1).contains("46632 - Wholesale of cement"));
        verifyNoInteractions(rpacpcApiService);
    }
}
