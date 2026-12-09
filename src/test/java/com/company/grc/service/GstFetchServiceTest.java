package com.company.grc.service;

import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.repository.GstDetailsRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests verifying RPACPC BV010 dd/MM/yyyy filingDate parsing, array field extraction,
 * and timely vs delayed filing calculations without external API calls.
 */
public class GstFetchServiceTest {

    private GstFetchService gstFetchService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        gstFetchService = new GstFetchService(
                Mockito.mock(GstDetailsRepository.class),
                Mockito.mock(EmailService.class),
                Mockito.mock(DeepvueApiService.class),
                Mockito.mock(RpacpcApiService.class)
        );
    }

    @Test
    void testRpacpcTimelyDdMmYyyyReturnsZeroDelaysAndMapsArrayCoreActivity() throws Exception {
        String rpacpcJson = """
                {
                  "status": "SUCCESS",
                  "data": {
                    "basicDetails": {
                      "aadharVerified": "No",
                      "Legal_Name": "MOHD  ASIF",
                      "gstin": "09AQBPA4924E1ZA",
                      "constitution": "Proprietorship",
                      "tradeNam": "M/S U.P.SCRAP TRADERS",
                      "ctj": "State - CBIC,Zone - MEERUT",
                      "aggreTurnOver": "Slab: Rs. 5 Cr. to 25 Cr.",
                      "businessNature": ["Retail Business", "Wholesale Business"],
                      "registrationDate": "01/07/2017",
                      "registrationStatus": "Active",
                      "memberDetails": ["MOHD ASIF"]
                    },
                    "branchDetails": {
                      "permanentAdd": {
                        "address": "ROORKEE ROAD, MUZAFFARNAGAR, UP, 251001"
                      }
                    },
                    "filingDetails": {
                      "currentYear": {
                        "filingStatus": [[
                          {"finYear": "2026-2027", "period": "October", "filingDate": "07/11/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "September", "filingDate": "10/10/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "August", "filingDate": "04/09/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "July", "filingDate": "08/08/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "June", "filingDate": "09/07/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "May", "filingDate": "09/06/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "April", "filingDate": "06/05/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "October", "filingDate": "16/11/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "September", "filingDate": "19/10/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "August", "filingDate": "18/09/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "July", "filingDate": "18/08/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "June", "filingDate": "17/07/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "May", "filingDate": "18/06/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "April", "filingDate": "18/05/2026", "returnType": "GSTR3B", "status": "Filed"}
                        ]]
                      },
                      "previousYear": {
                        "filingStatus": [[
                          {"finYear": "2025-2026", "period": "March", "filingDate": "10/04/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "February", "filingDate": "06/03/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "January", "filingDate": "03/02/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "December", "filingDate": "06/01/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "November", "filingDate": "06/12/2025", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "March", "filingDate": "21/04/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "February", "filingDate": "17/03/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "January", "filingDate": "18/02/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "December", "filingDate": "19/01/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "November", "filingDate": "18/12/2025", "returnType": "GSTR3B", "status": "Filed"}
                        ]]
                      }
                    }
                  }
                }
                """;

        JsonNode root = objectMapper.readTree(rpacpcJson);
        GstDetailsEntity entity = GstDetailsEntity.builder()
                .gstin("09AQBPA4924E1ZA")
                .build();

        gstFetchService.mapRpacpcJsonToEntity(entity, root, LocalDate.of(2026, 12, 3));

        assertEquals(0, entity.getDelayCountGstr1());
        assertEquals(0, entity.getDelayCountGstr3b());
        assertNull(entity.getDelayedMonthsGstr1());
        assertNull(entity.getDelayedMonthsGstr3b());
        assertEquals("Retail Business, Wholesale Business", entity.getCoreActivity());
        assertEquals("ROORKEE ROAD, MUZAFFARNAGAR, UP, 251001", entity.getAddress());
        assertEquals("MOHD ASIF", entity.getPromoters());
        assertEquals(LocalDate.of(2017, 7, 1), entity.getRegistrationDate());
    }

    @Test
    void testRpacpcLateDdMmYyyyDatesCountDelaysAndFormatMonths() throws Exception {
        String rpacpcJson = """
                {
                  "status": "SUCCESS",
                  "data": {
                    "basicDetails": {
                      "gstin": "27ABCDE1234F1Z5",
                      "tradeNam": "LATE TRADER",
                      "aggreTurnOver": "Slab: Rs. 5 Cr. to 25 Cr.",
                      "registrationStatus": "Active"
                    },
                    "filingDetails": {
                      "currentYear": {
                        "filingStatus": [[
                          {"finYear": "2026-2027", "period": "October", "filingDate": "15/11/2026", "returnType": "GSTR1"},
                          {"finYear": "2026-2027", "period": "September", "filingDate": "09/10/2026", "returnType": "GSTR1"},
                          {"finYear": "2026-2027", "period": "October", "filingDate": "25/11/2026", "returnType": "GSTR3B"},
                          {"finYear": "2026-2027", "period": "September", "filingDate": "24/10/2026", "returnType": "GSTR3B"}
                        ]]
                      }
                    }
                  }
                }
                """;

        JsonNode root = objectMapper.readTree(rpacpcJson);
        GstDetailsEntity entity = GstDetailsEntity.builder()
                .gstin("27ABCDE1234F1Z5")
                .build();

        gstFetchService.mapRpacpcJsonToEntity(entity, root, LocalDate.of(2026, 12, 3));

        // Only September and October 2026 are in window because earliestFilingMonth = Sep 2026.
        // GSTR-1: Sep filed 09/10 <= 11/10 (on time), Oct filed 15/11 > 11/11 (delayed).
        // GSTR-3B: Sep filed 24/10 <= 25/10 (on time), Oct filed 25/11 > 21/11 (delayed).
        assertEquals(1, entity.getDelayCountGstr1());
        assertEquals("Oct", entity.getDelayedMonthsGstr1());
        assertEquals(1, entity.getDelayCountGstr3b());
        assertEquals("Oct", entity.getDelayedMonthsGstr3b());
    }

    @Test
    void testRpacpcTcsTimelyReturnsZeroDelaysAndMapsGstStatus() throws Exception {
        String tcsJson = """
                {
                  "status": "SUCCESS",
                  "data": {
                    "basicDetails": {
                      "gstin": "29AAACR4849R2ZG",
                      "Legal_Name": "Tata Consultancy Services Limited",
                      "tradeNam": "Tata Consultancy Services Limited",
                      "constitution": "Public Limited Company",
                      "aggreTurnOver": "Slab: Rs. 500 Cr. and above",
                      "aadharVerified": "No",
                      "registrationDate": "01/07/2017",
                      "registrationStatus": "Active",
                      "businessNature": ["Export", "Import", "Supplier of Services", "Recipient of Goods or Services", "EOU / STP / EHTP", "Office / Sale Office"],
                      "memberDetails": ["KUNCHITHAM KRITHIVASAN ", "Aarthi Subramanian "]
                    },
                    "branchDetails": {
                      "permanentAdd": {
                        "address": "Information Technology Park Ltd, Pioneer Building, Whitefield Road, Bengaluru, Karnataka, 560066"
                      }
                    },
                    "filingDetails": {
                      "currentYear": {
                        "filingStatus": [[
                          {"finYear": "2026-2027", "period": "October", "filingDate": "10/11/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "September", "filingDate": "10/10/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "August", "filingDate": "09/09/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "July", "filingDate": "10/08/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "June", "filingDate": "10/07/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "May", "filingDate": "10/06/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "April", "filingDate": "08/05/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "October", "filingDate": "19/11/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "September", "filingDate": "15/10/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "August", "filingDate": "18/09/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "July", "filingDate": "20/08/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "June", "filingDate": "17/07/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "May", "filingDate": "19/06/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "April", "filingDate": "19/05/2026", "returnType": "GSTR3B", "status": "Filed"}
                        ]]
                      },
                      "previousYear": {
                        "filingStatus": [[
                          {"finYear": "2025-2026", "period": "March", "filingDate": "09/04/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "February", "filingDate": "10/03/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "January", "filingDate": "10/02/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "December", "filingDate": "09/01/2026", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "November", "filingDate": "09/12/2025", "returnType": "GSTR1", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "March", "filingDate": "20/04/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "February", "filingDate": "19/03/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "January", "filingDate": "19/02/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "December", "filingDate": "19/01/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2025-2026", "period": "November", "filingDate": "19/12/2025", "returnType": "GSTR3B", "status": "Filed"}
                        ]]
                      }
                    }
                  }
                }
                """;

        JsonNode root = objectMapper.readTree(tcsJson);
        GstDetailsEntity entity = GstDetailsEntity.builder()
                .gstin("29AAACR4849R2ZG")
                .build();

        gstFetchService.mapRpacpcJsonToEntity(entity, root, LocalDate.of(2026, 12, 3));

        assertEquals(0, entity.getDelayCountGstr1());
        assertEquals(0, entity.getDelayCountGstr3b());
        assertNull(entity.getDelayedMonthsGstr1());
        assertNull(entity.getDelayedMonthsGstr3b());
        assertEquals("Active", entity.getGstStatus());
        assertEquals("Public Limited Company", entity.getGstType());
        assertEquals("500 Cr. and above", entity.getAggregateTurnover());
        assertTrue(entity.getCoreActivity().contains("Supplier of Services"));
        assertTrue(entity.getPromoters().contains("KUNCHITHAM KRITHIVASAN"));
    }

    @Test
    void testRpacpcCountsAprMayJunJulLateWhenFiledNextButOneMonthAndKeepsAugSepOctOnTime() throws Exception {
        String json = """
                {
                  "status": "SUCCESS",
                  "data": {
                    "basicDetails": {
                      "gstin": "09AAEPB6978Q1ZW",
                      "tradeNam": "AMAN TRADING CO.",
                      "aggreTurnOver": "Slab: Rs. 5 Cr. to 25 Cr.",
                      "registrationStatus": "Active"
                    },
                    "filingDetails": {
                      "currentYear": {
                        "filingStatus": [[
                          {"finYear": "2026-2027", "period": "October",   "filingDate": "20/11/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "September", "filingDate": "20/10/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "August",    "filingDate": "21/09/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "July",      "filingDate": "23/08/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "June",      "filingDate": "11/08/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "May",       "filingDate": "10/07/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "April",     "filingDate": "16/06/2026", "returnType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "period": "October",   "filingDate": "10/11/2026", "returnType": "GSTR1",  "status": "Filed"},
                          {"finYear": "2026-2027", "period": "September", "filingDate": "10/10/2026", "returnType": "GSTR1",  "status": "Filed"},
                          {"finYear": "2026-2027", "period": "August",    "filingDate": "10/09/2026", "returnType": "GSTR1",  "status": "Filed"},
                          {"finYear": "2026-2027", "period": "July",      "filingDate": "10/08/2026", "returnType": "GSTR1",  "status": "Filed"},
                          {"finYear": "2026-2027", "period": "June",      "filingDate": "10/07/2026", "returnType": "GSTR1",  "status": "Filed"},
                          {"finYear": "2026-2027", "period": "May",       "filingDate": "15/06/2026", "returnType": "GSTR1",  "status": "Filed"},
                          {"finYear": "2026-2027", "period": "April",     "filingDate": "10/05/2026", "returnType": "GSTR1",  "status": "Filed"}
                        ]]
                      }
                    }
                  }
                }
                """;

        JsonNode root = objectMapper.readTree(json);
        GstDetailsEntity entity = GstDetailsEntity.builder().gstin("09AAEPB6978Q1ZW").build();

        gstFetchService.mapRpacpcJsonToEntity(entity, root, LocalDate.of(2026, 12, 5));

        assertEquals(1, entity.getDelayCountGstr1());
        assertEquals("May", entity.getDelayedMonthsGstr1());
        assertEquals(4, entity.getDelayCountGstr3b());
        assertEquals("Apr, May, Jun, Jul", entity.getDelayedMonthsGstr3b());
    }

    @Test
    void testRefreshFromApiFailurePreservesPreviousLastApiSync() {
        GstDetailsRepository repo = Mockito.mock(GstDetailsRepository.class);
        RpacpcApiService rpacpc = Mockito.mock(RpacpcApiService.class);
        DeepvueApiService deepvue = Mockito.mock(DeepvueApiService.class);
        GstFetchService service = new GstFetchService(repo, Mockito.mock(EmailService.class), deepvue, rpacpc);

        java.time.LocalDateTime priorSync = java.time.LocalDateTime.of(2026, 10, 1, 10, 0);
        GstDetailsEntity existing = GstDetailsEntity.builder()
                .gstin("27ABCDE1234F1Z5")
                .gstStatus("Active")
                .dataSource("API")
                .apiError(false)
                .lastApiSync(priorSync)
                .build();

        Mockito.when(repo.findById("27ABCDE1234F1Z5")).thenReturn(java.util.Optional.of(existing));
        Mockito.when(repo.save(Mockito.any(GstDetailsEntity.class))).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(rpacpc.fetchGstDetails("27ABCDE1234F1Z5")).thenThrow(new RuntimeException("RPACPC down"));
        Mockito.when(deepvue.fetchGstDetails("27ABCDE1234F1Z5")).thenThrow(new RuntimeException("Deepvue down"));

        assertThrows(RuntimeException.class, () -> service.refreshFromApi("27ABCDE1234F1Z5"));
        assertTrue(Boolean.TRUE.equals(existing.getApiError()));
        assertEquals("Error", existing.getDataSource());
        assertEquals(priorSync, existing.getLastApiSync());
    }

    @Test
    void testRpacpcCapturesDelayedMonthsFromTopLevelFilingStatusAndNumericPeriod() throws Exception {
        String json = """
                {
                  "status": "SUCCESS",
                  "data": {
                    "basicDetails": {
                      "gstin": "06AETPS3527H1Z2",
                      "tradeNam": "CHHABRA STEEL TRADERS",
                      "aggreTurnOver": "Slab: Rs. 5 Cr. to 25 Cr.",
                      "registrationStatus": "Active"
                    },
                    "filingStatus": [
                      {"fin_year": "2026-2027", "month": "04", "date_of_filling": "10/05/2026", "rtnType": "GSTR1", "status": "Filed"},
                      {"fin_year": "2026-2027", "month": "05", "date_of_filling": "10/06/2026", "rtnType": "GSTR1", "status": "Filed"},
                      {"fin_year": "2026-2027", "month": "06", "date_of_filling": "20/07/2026", "rtnType": "GSTR1", "status": "Filed"},
                      {"fin_year": "2026-2027", "month": "07", "date_of_filling": "18/08/2026", "rtnType": "GSTR1", "status": "Filed"},
                      {"fin_year": "2026-2027", "month": "08", "date_of_filling": "10/09/2026", "rtnType": "GSTR1", "status": "Filed"},
                      {"fin_year": "2026-2027", "month": "09", "date_of_filling": "10/10/2026", "rtnType": "GSTR1", "status": "Filed"},
                      {"fin_year": "2026-2027", "month": "10", "date_of_filling": "10/11/2026", "rtnType": "GSTR1", "status": "Filed"}
                    ],
                    "filingDetails": {
                      "fy2026_2027": {
                        "filingStatus": [
                          {"finYear": "2026-2027", "taxPrd": "4",  "filingDate": "20/05/2026", "retType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "taxPrd": "5",  "filingDate": "20/06/2026", "retType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "taxPrd": "6",  "filingDate": "20/07/2026", "retType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "taxPrd": "7",  "filingDate": "20/08/2026", "retType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "taxPrd": "8",  "filingDate": "25/09/2026", "retType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "taxPrd": "9",  "filingDate": "20/10/2026", "retType": "GSTR3B", "status": "Filed"},
                          {"finYear": "2026-2027", "taxPrd": "10", "filingDate": "20/11/2026", "retType": "GSTR3B", "status": "Filed"}
                        ]
                      }
                    }
                  }
                }
                """;

        JsonNode root = objectMapper.readTree(json);
        GstDetailsEntity entity = GstDetailsEntity.builder().gstin("06AETPS3527H1Z2").build();

        gstFetchService.mapRpacpcJsonToEntity(entity, root, LocalDate.of(2026, 12, 5));

        assertEquals(2, entity.getDelayCountGstr1());
        assertEquals("Jun, Jul", entity.getDelayedMonthsGstr1());
        assertEquals(1, entity.getDelayCountGstr3b());
        assertEquals("Aug", entity.getDelayedMonthsGstr3b());
    }
}
