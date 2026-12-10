package com.company.grc.service;

import com.company.grc.dto.ClientDto;
import com.company.grc.entity.ClientEntity;
import com.company.grc.entity.ClientVendorMappingEntity;
import com.company.grc.entity.GrcScoreEntity;
import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.entity.PanHsnConfigEntity;
import com.company.grc.repository.ClientLogoRepository;
import com.company.grc.repository.ClientRepository;
import com.company.grc.repository.ClientVendorMappingRepository;
import com.company.grc.repository.GrcScoreRepository;
import com.company.grc.repository.GstDetailsRepository;
import com.company.grc.repository.MsmeDetailsRepository;
import com.company.grc.repository.PanHsnConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

/**
 * Unit tests verifying ClientService uses batched / scalar projection queries
 * instead of N+1 lookups or downloading full logo/MSME JSON blobs.
 */
public class ClientServiceTest {

    private ClientRepository clientRepository;
    private ClientLogoRepository clientLogoRepository;
    private ClientVendorMappingRepository mappingRepository;
    private GstDetailsRepository gstDetailsRepository;
    private GrcScoreRepository grcScoreRepository;
    private PanHsnConfigRepository panHsnConfigRepository;
    private MsmeDetailsRepository msmeDetailsRepository;
    private GrcCalculationService grcCalculationService;
    private ClientService clientService;

    @BeforeEach
    void setUp() {
        clientRepository = Mockito.mock(ClientRepository.class);
        clientLogoRepository = Mockito.mock(ClientLogoRepository.class);
        mappingRepository = Mockito.mock(ClientVendorMappingRepository.class);
        gstDetailsRepository = Mockito.mock(GstDetailsRepository.class);
        grcScoreRepository = Mockito.mock(GrcScoreRepository.class);
        panHsnConfigRepository = Mockito.mock(PanHsnConfigRepository.class);
        msmeDetailsRepository = Mockito.mock(MsmeDetailsRepository.class);
        grcCalculationService = Mockito.mock(GrcCalculationService.class);

        clientService = new ClientService(
                clientRepository,
                clientLogoRepository,
                mappingRepository,
                gstDetailsRepository,
                grcScoreRepository,
                panHsnConfigRepository,
                msmeDetailsRepository,
                grcCalculationService,
                "https://grc.scrapli.in"
        );
    }

    @Test
    void getAllClients_usesScalarSummariesAndGroupedCountsWithoutPerClientQueries() {
        ClientRepository.ClientSummaryProjection aarti = Mockito.mock(ClientRepository.ClientSummaryProjection.class);
        when(aarti.getId()).thenReturn(92L);
        when(aarti.getClientName()).thenReturn("AARTI STEEL INTERNATIONAL LIMITED");
        when(aarti.getClientGstin()).thenReturn("03AAUCA5169P2ZW");
        when(aarti.getHasInlineLogo()).thenReturn(true);
        when(aarti.getCreatedAt()).thenReturn(LocalDateTime.of(2026, 11, 28, 22, 53));

        ClientVendorMappingRepository.ClientVendorCountProjection count92 =
                Mockito.mock(ClientVendorMappingRepository.ClientVendorCountProjection.class);
        when(count92.getClientId()).thenReturn(92L);
        when(count92.getVendorCount()).thenReturn(15L);

        when(clientRepository.findAllClientSummaries()).thenReturn(List.of(aarti));
        when(mappingRepository.countVendorsGroupedByClient()).thenReturn(List.of(count92));
        when(clientLogoRepository.findAllGstinsWithLogo()).thenReturn(Collections.emptyList());

        List<ClientDto.ClientResponseDto> result = clientService.getAllClients();

        assertEquals(1, result.size());
        assertEquals(15L, result.get(0).getVendorCount());
        assertTrue(Boolean.TRUE.equals(result.get(0).getHasLogo()));
        assertEquals("/api/admin/clients/92/logo", result.get(0).getLogoUrl());

        verify(clientRepository, never()).findAll();
        verify(mappingRepository, never()).countByClientId(any());
        verify(clientLogoRepository, never()).existsByGstinIgnoreCase(any());
    }

    @Test
    void getMappedVendors_batches15VendorsWithoutPerVendorQueriesOrFullTableBlobLoads() {
        ClientEntity aartiClient = ClientEntity.builder()
                .id(92L)
                .clientName("AARTI STEEL INTERNATIONAL LIMITED")
                .clientGstin("03AAUCA5169P2ZW")
                .build();
        when(clientRepository.findById(92L)).thenReturn(Optional.of(aartiClient));

        List<ClientVendorMappingEntity> mappings = new ArrayList<>();
        List<GstDetailsEntity> gstRows = new ArrayList<>();
        List<GrcScoreEntity> scoreRows = new ArrayList<>();
        List<ClientVendorMappingRepository.MappingSummaryProjection> summaryRows = new ArrayList<>();

        for (int i = 1; i <= 15; i++) {
            String gstin = String.format("03AAAAA%04dA1Z%d", i, i % 9);
            String pan = gstin.substring(2, 12);
            ClientVendorMappingEntity mapping = ClientVendorMappingEntity.builder()
                    .id((long) i)
                    .client(aartiClient)
                    .vendorGstin(i == 1 ? gstin.toLowerCase() : gstin)
                    .mappedAt(LocalDateTime.of(2026, 12, 1, 10, 0).plusMinutes(i))
                    .build();
            mappings.add(mapping);

            gstRows.add(GstDetailsEntity.builder()
                    .gstin(gstin)
                    .tradeName("Vendor Trade " + i)
                    .legalName("Vendor Legal " + i)
                    .gstStatus("Active")
                    .registrationDate(LocalDate.of(2020, 1, 1))
                    .panNumber(pan)
                    .delayCountGstr1(0)
                    .delayCountGstr3b(0)
                    .lastApiSync(LocalDateTime.of(2026, 12, 5, 9, 0))
                    .build());

            scoreRows.add(GrcScoreEntity.builder()
                    .gstin(gstin)
                    .score(10 + i)
                    .build());

            ClientVendorMappingRepository.MappingSummaryProjection proj =
                    Mockito.mock(ClientVendorMappingRepository.MappingSummaryProjection.class);
            when(proj.getClientId()).thenReturn(92L);
            when(proj.getClientName()).thenReturn("AARTI STEEL INTERNATIONAL LIMITED");
            when(proj.getClientGstin()).thenReturn("03AAUCA5169P2ZW");
            when(proj.getVendorGstin()).thenReturn(gstin);
            when(proj.getMappedAt()).thenReturn(mapping.getMappedAt());
            summaryRows.add(proj);
        }

        MsmeDetailsRepository.MsmeSummaryProjection msme1 = Mockito.mock(MsmeDetailsRepository.MsmeSummaryProjection.class);
        when(msme1.getGstin()).thenReturn("03AAAAA0001A1Z1");
        when(msme1.getPanNumber()).thenReturn("AAAAA0001A");
        when(msme1.getMsmeStatus()).thenReturn("VERIFIED");
        when(msme1.getLastFetchedAt()).thenReturn(LocalDateTime.of(2026, 12, 8, 11, 0));

        PanHsnConfigEntity hsn1 = PanHsnConfigEntity.builder()
                .pan("AAAAA0001A")
                .isApplicable(Boolean.TRUE)
                .build();

        when(mappingRepository.findByClientId(92L)).thenReturn(mappings);
        when(mappingRepository.findMappingSummariesByVendorGstinIn(anyCollection())).thenReturn(summaryRows);
        when(gstDetailsRepository.findByGstinUpperIn(anyCollection())).thenReturn(gstRows);
        when(grcScoreRepository.findByGstinUpperIn(anyCollection())).thenReturn(scoreRows);
        when(panHsnConfigRepository.findByPanUpperIn(anyCollection())).thenReturn(List.of(hsn1));
        when(msmeDetailsRepository.findSummariesByGstinOrPanIn(anyCollection(), anyCollection())).thenReturn(List.of(msme1));

        List<ClientDto.MappedVendorDto> vendors = clientService.getMappedVendors(92L);

        assertEquals(15, vendors.size());
        assertEquals("Vendor Trade 1", vendors.get(0).getTradeName());
        assertEquals(11, vendors.get(0).getGrcScore());
        assertEquals(Boolean.TRUE, vendors.get(0).getMsmeRegistered());
        assertEquals(Boolean.TRUE, vendors.get(0).getTdsApplicable());
        assertNotNull(vendors.get(0).getMsmeLastFetchedAt());
        assertEquals(1, vendors.get(0).getLinkedClientCount());

        // Critical regression checks: no N+1 findById calls, no full MSME/client-mapping blob scans
        verify(mappingRepository, never()).findAllWithClient();
        verify(msmeDetailsRepository, never()).findAll();
        verify(gstDetailsRepository, never()).findById(any());
        verify(gstDetailsRepository, never()).findByGstinNormalized(any());
        verify(grcScoreRepository, never()).findById(any());
        verify(grcScoreRepository, never()).findByGstinNormalized(any());
        verify(panHsnConfigRepository, never()).findById(any());
    }

    @Test
    void getAllMappedVendors_combinesMappedAndUnassignedVendorsInBatch() {
        ClientVendorMappingRepository.MappingSummaryProjection mappedProj =
                Mockito.mock(ClientVendorMappingRepository.MappingSummaryProjection.class);
        when(mappedProj.getClientId()).thenReturn(92L);
        when(mappedProj.getClientName()).thenReturn("AARTI STEEL INTERNATIONAL LIMITED");
        when(mappedProj.getClientGstin()).thenReturn("03AAUCA5169P2ZW");
        when(mappedProj.getVendorGstin()).thenReturn("03AAAAA0001A1Z1");
        when(mappedProj.getMappedAt()).thenReturn(LocalDateTime.of(2026, 12, 8, 12, 0));

        GstDetailsEntity mappedGst = GstDetailsEntity.builder()
                .gstin("03AAAAA0001A1Z1")
                .tradeName("Mapped Supplier")
                .legalName("Mapped Supplier Pvt Ltd")
                .gstStatus("Active")
                .panNumber("AAAAA0001A")
                .build();
        GstDetailsEntity unassignedGst = GstDetailsEntity.builder()
                .gstin("27BBBBB0002B1Z2")
                .tradeName("Unassigned Supplier")
                .legalName("Unassigned Supplier LLP")
                .gstStatus("Active")
                .panNumber("BBBBB0002B")
                .build();

        when(mappingRepository.findAllMappingSummaries()).thenReturn(List.of(mappedProj));
        when(gstDetailsRepository.findAll()).thenReturn(List.of(mappedGst, unassignedGst));
        when(grcScoreRepository.findAll()).thenReturn(List.of(
                GrcScoreEntity.builder().gstin("03AAAAA0001A1Z1").score(12).build(),
                GrcScoreEntity.builder().gstin("27BBBBB0002B1Z2").score(25).build()
        ));
        when(panHsnConfigRepository.findAll()).thenReturn(Collections.emptyList());
        when(msmeDetailsRepository.findAllSummaries()).thenReturn(Collections.emptyList());

        List<ClientDto.MappedVendorDto> allVendors = clientService.getAllMappedVendors();

        assertEquals(2, allVendors.size());
        assertEquals("03AAAAA0001A1Z1", allVendors.get(0).getVendorGstin());
        assertEquals(12, allVendors.get(0).getGrcScore());
        assertEquals("Unassigned", allVendors.get(1).getClientName());
        assertEquals(25, allVendors.get(1).getGrcScore());

        verify(mappingRepository, never()).findAllWithClient();
        verify(msmeDetailsRepository, never()).findAll();
        verify(grcScoreRepository, never()).findById(any());
        verify(panHsnConfigRepository, never()).findById(any());
    }

    @Test
    void replaceClientVendors_deduplicatesCaseAndWhitespaceWithoutPerRowExistenceQueries() {
        ClientEntity client = ClientEntity.builder()
                .id(88L)
                .clientName("PRIME STEEL PROCESSORS PRIVATE LIMITED")
                .clientGstin("03AANCP6886H1ZW")
                .build();
        when(clientRepository.findById(88L)).thenReturn(Optional.of(client));
        when(mappingRepository.findByClientId(88L)).thenReturn(Collections.emptyList());
        when(gstDetailsRepository.findByGstinUpperIn(anyCollection())).thenReturn(List.of(
                GstDetailsEntity.builder().gstin("03BKPPK5618A1ZG").build(),
                GstDetailsEntity.builder().gstin("09AAACA9942Q1ZY").build()
        ));

        List<String> mapped = clientService.replaceClientVendors(88L, List.of(
                "03BKPPK5618A1ZG",
                " 03bkppk5618a1zg ",
                "09AAACA9942Q1ZY",
                "   "
        ));

        assertEquals(List.of("03BKPPK5618A1ZG", "09AAACA9942Q1ZY"), mapped);
        var order = inOrder(mappingRepository);
        order.verify(mappingRepository).deleteByClientId(88L);
        order.verify(mappingRepository).flush();
        order.verify(mappingRepository).saveAll(argThat(iterable -> {
            int count = 0;
            for (ClientVendorMappingEntity ignored : iterable) count++;
            return count == 2;
        }));
        order.verify(mappingRepository).flush();
        verify(mappingRepository, never()).existsByClientIdAndVendorGstin(any(), any());
        verify(grcCalculationService, never()).calculateScore(any());
    }
}
