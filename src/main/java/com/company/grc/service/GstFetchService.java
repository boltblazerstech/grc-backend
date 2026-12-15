package com.company.grc.service;

import com.company.grc.dto.DeepvueGstDto;
import com.company.grc.entity.GstDetailsEntity;
import com.company.grc.repository.GstDetailsRepository;
import com.company.grc.service.DeepvueApiService.DeepvueApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

@Service
public class GstFetchService {

    private static final java.util.regex.Pattern GSTIN_PATTERN = java.util.regex.Pattern
            .compile("^(?:0[1-9]|[12][0-9]|3[0-8]|97|99)[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    private final GstDetailsRepository gstDetailsRepository;
    private final EmailService emailService;
    private final DeepvueApiService deepvueApiService;
    private final RpacpcApiService rpacpcApiService;

    @Autowired
    public GstFetchService(GstDetailsRepository gstDetailsRepository,
            EmailService emailService,
            DeepvueApiService deepvueApiService,
            RpacpcApiService rpacpcApiService) {
        this.gstDetailsRepository = gstDetailsRepository;
        this.emailService = emailService;
        this.deepvueApiService = deepvueApiService;
        this.rpacpcApiService = rpacpcApiService;
    }

    public void validateGstin(String gstin) {
        if (gstin == null || gstin.isBlank() || gstin.equals("0") || !GSTIN_PATTERN.matcher(gstin).matches()) {
            throw new IllegalArgumentException("Invalid GSTIN supplied: [" + (gstin == null ? "null" : gstin) + "]");
        }
    }

    /**
     * Returns existing GST details from DB.
     * If not found, calls Deepvue API to fetch and store; on API error stores a
     * stub with apiError=true.
     */
    @Transactional
    public GstDetailsEntity getGstDetails(String gstin) {
        String trimmed = (gstin != null) ? gstin.trim().toUpperCase(Locale.ROOT) : null;
        validateGstin(trimmed);
        Optional<GstDetailsEntity> existing = gstDetailsRepository.findById(trimmed);
        if (existing.isPresent()) {
            GstDetailsEntity entity = existing.get();
            if (Boolean.TRUE.equals(entity.getIsTrashed())) {
                entity.setIsTrashed(false);
                return gstDetailsRepository.save(entity);
            }
            return entity;
        }
        return fetchAndSaveFromApi(trimmed);
    }

    /**
     * Calls RPACPC / Deepvue API, maps response to entity and saves.
     * On API error, saves an error stub with apiError=true.
     */
    @Transactional
    public GstDetailsEntity fetchAndSaveFromApi(String gstin) {
        GstDetailsEntity entity = gstDetailsRepository.findById(gstin).orElseGet(() ->
                GstDetailsEntity.builder()
                        .gstin(gstin)
                        .source("API")
                        .dataSource("API")
                        .apiError(false)
                        .lastApiSync(LocalDateTime.now())
                        .createdAt(LocalDateTime.now())
                        .delayCountGstr1(0)
                        .delayCountGstr3b(0)
                        .build()
        );
        entity.setIsTrashed(false);

        try {
            // 1. Try RPACPC API first
            try {
                com.fasterxml.jackson.databind.JsonNode rpacpcData = rpacpcApiService.fetchGstDetails(gstin);
                mapRpacpcJsonToEntity(entity, rpacpcData);
                entity.setSource("API");
                entity.setDataSource("API");
                entity.setApiError(false);
                entity.setLastApiSync(LocalDateTime.now());
                GstDetailsEntity saved = gstDetailsRepository.save(entity);
                emailService.sendNewGstNotification(gstin);
                return saved;
            } catch (Exception rpacpcEx) {
                System.err.println("RPACPC fetch failed for " + gstin + ": " + rpacpcEx.getMessage() + ". Trying fallback if available.");
                // Fallback to Deepvue if RPACPC fails
                DeepvueGstDto.DataPayload data = deepvueApiService.fetchGstDetails(gstin);
                mapApiDataToEntity(entity, data);
                entity.setSource("API");
                entity.setDataSource("API");
                entity.setApiError(false);
                entity.setLastApiSync(LocalDateTime.now());
                GstDetailsEntity saved = gstDetailsRepository.save(entity);
                emailService.sendNewGstNotification(gstin);
                return saved;
            }
        } catch (Exception e) {
            System.err.println("fetchAndSaveFromApi failed for GSTIN " + gstin + ": " + e.getMessage());

            String errMsg = e.getMessage() != null ? e.getMessage() : "Unknown API Error";
            if (errMsg.length() > 50) {
                errMsg = errMsg.substring(0, 47) + "...";
            }

            GstDetailsEntity errorEntity = GstDetailsEntity.builder()
                    .gstin(gstin)
                    .source(errMsg)
                    .dataSource("Error")
                    .apiError(true)
                    .createdAt(LocalDateTime.now())
                    .delayCountGstr1(0)
                    .delayCountGstr3b(0)
                    .build();
            return gstDetailsRepository.save(errorEntity);
        }
    }

    /**
     * Refreshes an existing GSTIN from RPACPC / Deepvue API.
     * Used by admin-triggered refresh. Creates entity if it doesn't exist.
     * Throws RuntimeException if the API call fails (so caller can record error).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GstDetailsEntity refreshFromApi(String gstin) {
        GstDetailsEntity entity = gstDetailsRepository.findById(gstin)
                .orElseGet(() -> GstDetailsEntity.builder()
                        .gstin(gstin)
                        .createdAt(LocalDateTime.now())
                        .delayCountGstr1(0)
                        .delayCountGstr3b(0)
                        .build());
        try {
            try {
                com.fasterxml.jackson.databind.JsonNode rpacpcData = rpacpcApiService.fetchGstDetails(gstin);
                mapRpacpcJsonToEntity(entity, rpacpcData);
            } catch (Exception rpacpcEx) {
                System.err.println("RPACPC refresh failed for " + gstin + ": " + rpacpcEx.getMessage() + ". Trying fallback.");
                DeepvueGstDto.DataPayload data = deepvueApiService.fetchGstDetails(gstin);
                mapApiDataToEntity(entity, data);
            }
            entity.setSource("API");
            entity.setDataSource("API");
            entity.setApiError(false);
            entity.setLastApiSync(LocalDateTime.now());
            return gstDetailsRepository.save(entity);
        } catch (Exception e) {
            entity.setApiError(true);
            entity.setDataSource("Error");
            // Do not update lastApiSync on failure so staleness checks reflect only successful API syncs
            gstDetailsRepository.save(entity);
            throw new RuntimeException("API error for GSTIN " + gstin + ": " + e.getMessage());
        }
    }

    private void mapRpacpcJsonToEntity(GstDetailsEntity entity, com.fasterxml.jackson.databind.JsonNode root) {
        mapRpacpcJsonToEntity(entity, root, LocalDate.now());
    }

    void mapRpacpcJsonToEntity(GstDetailsEntity entity, com.fasterxml.jackson.databind.JsonNode root, LocalDate today) {
        com.fasterxml.jackson.databind.JsonNode data = root;
        if (root.has("data") && root.get("data").isObject()) {
            data = root.get("data");
        } else if (root.has("result") && root.get("result").isObject()) {
            data = root.get("result");
        }

        com.fasterxml.jackson.databind.JsonNode basic = data;
        if (data.has("basicDetails") && data.get("basicDetails").isObject()) {
            basic = data.get("basicDetails");
        }

        String tradeName = getFirstJsonText(basic, "tradeName", "trade_name", "business_name", "tradeNam");
        if (tradeName == null) tradeName = getFirstJsonText(data, "tradeName", "trade_name", "business_name", "tradeNam");
        if ("NA".equalsIgnoreCase(tradeName)) tradeName = null;

        String legalName = getFirstJsonText(basic, "Legal_Name", "legalName", "legal_name", "lgnm");
        if (legalName == null) legalName = getFirstJsonText(data, "Legal_Name", "legalName", "legal_name", "lgnm");

        if (tradeName == null) tradeName = legalName;
        if (legalName == null) legalName = tradeName;
        entity.setTradeName(tradeName);
        entity.setLegalName(legalName);

        String gstType = getFirstJsonText(basic, "constitution", "constitutionOfBusiness", "constitution_of_business", "ctb", "taxpayer_type");
        if (gstType == null) gstType = getFirstJsonText(data, "constitution", "constitutionOfBusiness", "constitution_of_business", "ctb", "taxpayer_type");
        if (gstType != null) entity.setGstType(gstType);

        String status = getFirstJsonText(basic, "registrationStatus", "sts", "gstinStatus", "status", "gstStatus");
        if (status == null) status = getFirstJsonText(data, "registrationStatus", "sts", "gstinStatus", "status", "gstStatus");
        if (status != null) entity.setGstStatus(status);

        String pan = getFirstJsonText(basic, "panNumber", "pan_number", "pan");
        if (pan == null) pan = getFirstJsonText(data, "panNumber", "pan_number", "pan");
        if (pan == null && entity.getGstin() != null && entity.getGstin().length() >= 12) {
            pan = entity.getGstin().substring(2, 12);
        }
        if (pan != null) entity.setPanNumber(pan);

        String regDateStr = getFirstJsonText(basic, "registrationDate", "rgdt", "dateOfRegistration", "date_of_registration");
        if (regDateStr == null) regDateStr = getFirstJsonText(data, "registrationDate", "rgdt", "dateOfRegistration", "date_of_registration");
        LocalDate parsedRegDate = parseFlexibleDate(regDateStr);
        if (parsedRegDate != null) {
            entity.setRegistrationDate(parsedRegDate);
        }

        String address = data.path("branchDetails").path("permanentAdd").path("address").asText(null);
        if (address == null || address.isBlank()) {
            address = getFirstJsonText(basic, "address", "principalAddress", "pradr", "ctj", "jurisdiction");
        }
        if (address == null) address = getFirstJsonText(data, "address", "principalAddress", "pradr", "ctj", "jurisdiction");
        if (address != null && !address.isBlank()) entity.setAddress(address.trim());

        String coreAct = getFirstJsonText(basic, "businessNature", "natureOfCoreBusinessActivityDescription", "coreActivity", "nature_of_business");
        if (coreAct == null) coreAct = getFirstJsonText(data, "businessNature", "natureOfCoreBusinessActivityDescription", "coreActivity", "nature_of_business");
        if (coreAct != null) entity.setCoreActivity(coreAct);

        String promoters = getFirstJsonText(basic, "memberDetails", "promoters");
        if (promoters == null) promoters = getFirstJsonText(data, "memberDetails", "promoters");
        if (promoters != null) entity.setPromoters(promoters);

        String turnover = getFirstJsonText(basic, "aggreTurnOver", "aggreTurnOverFY", "annualTurnover", "turnover", "aggregateTurnover");
        if (turnover == null) turnover = getFirstJsonText(data, "aggreTurnOver", "aggreTurnOverFY", "annualTurnover", "turnover", "aggregateTurnover");
        entity.setAggregateTurnover(cleanTurnover(turnover));

        String aadhaar = getFirstJsonText(basic, "aadharVerified", "aadhaarValidation", "aadhaar_validation");
        if (aadhaar == null) aadhaar = getFirstJsonText(data, "aadharVerified", "aadhaarValidation", "aadhaar_validation");
        if (aadhaar != null) entity.setAadhaarValidation(aadhaar);

        // Process return filing status and enforce < 3 Cr delay exemption
        parseRpacpcFilings(entity, data, today);
        applyTurnoverDelayReset(entity);
    }

    private String getFirstJsonText(com.fasterxml.jackson.databind.JsonNode node, String... keys) {
        if (node == null) return null;
        for (String k : keys) {
            if (node.hasNonNull(k)) {
                com.fasterxml.jackson.databind.JsonNode child = node.get(k);
                if (child.isArray()) {
                    List<String> parts = new ArrayList<>();
                    for (com.fasterxml.jackson.databind.JsonNode item : child) {
                        if (item != null && !item.isNull()) {
                            String itemText = item.asText("").trim();
                            if (!itemText.isBlank()) {
                                parts.add(itemText);
                            }
                        }
                    }
                    if (!parts.isEmpty()) {
                        return String.join(", ", parts);
                    }
                } else {
                    String val = child.asText();
                    if (val != null && !val.trim().isBlank()) return val.trim();
                }
            }
        }
        return null;
    }

    private void parseRpacpcFilings(GstDetailsEntity entity, com.fasterxml.jackson.databind.JsonNode data, LocalDate today) {
        List<DeepvueGstDto.FilingEntry> entries = extractRpacpcFilingEntriesFromData(data);
        if (!entries.isEmpty()) {
            DeepvueGstDto.DataPayload payload = new DeepvueGstDto.DataPayload();
            payload.setFilingStatus(List.of(entries));
            calculateDelayCounts(entity, payload, today);
        }
    }

    /** Extracts filing entries from either root RPACPC response or unwrapped data/result node. */
    public List<DeepvueGstDto.FilingEntry> extractRpacpcFilingEntries(com.fasterxml.jackson.databind.JsonNode root) {
        if (root == null) return List.of();
        com.fasterxml.jackson.databind.JsonNode data = root;
        if (root.has("data") && root.get("data").isObject()) {
            data = root.get("data");
        } else if (root.has("result") && root.get("result").isObject()) {
            data = root.get("result");
        }
        return extractRpacpcFilingEntriesFromData(data);
    }

    private List<DeepvueGstDto.FilingEntry> extractRpacpcFilingEntriesFromData(com.fasterxml.jackson.databind.JsonNode data) {
        Map<String, DeepvueGstDto.FilingEntry> filingMap = new HashMap<>();
        if (data == null) return List.of();

        if (data.has("filingDetails")) {
            com.fasterxml.jackson.databind.JsonNode fd = data.get("filingDetails");
            if (fd.isArray()) {
                extractFilingEntries(fd, filingMap);
            } else if (fd.isObject()) {
                java.util.Iterator<Map.Entry<String, com.fasterxml.jackson.databind.JsonNode>> fields = fd.fields();
                while (fields.hasNext()) {
                    com.fasterxml.jackson.databind.JsonNode child = fields.next().getValue();
                    if (child == null) continue;
                    if (child.has("filingStatus")) {
                        extractFilingEntries(child.get("filingStatus"), filingMap);
                    } else if (child.has("filing_status")) {
                        extractFilingEntries(child.get("filing_status"), filingMap);
                    } else if (child.isArray() || child.isObject()) {
                        extractFilingEntries(child, filingMap);
                    }
                }
            }
        }
        if (data.has("filing_status")) {
            extractFilingEntries(data.get("filing_status"), filingMap);
        }
        if (data.has("filingStatus")) {
            extractFilingEntries(data.get("filingStatus"), filingMap);
        }
        return new java.util.ArrayList<>(filingMap.values());
    }

    private void extractFilingEntries(com.fasterxml.jackson.databind.JsonNode node, Map<String, DeepvueGstDto.FilingEntry> filingMap) {
        if (node == null) return;
        if (node.isArray()) {
            for (com.fasterxml.jackson.databind.JsonNode item : node) {
                if (item.isArray()) {
                    for (com.fasterxml.jackson.databind.JsonNode inner : item) {
                        processFilingNode(inner, filingMap);
                    }
                } else if (item.isObject()) {
                    processFilingNode(item, filingMap);
                }
            }
        } else if (node.isObject()) {
            processFilingNode(node, filingMap);
        }
    }

    private void processFilingNode(com.fasterxml.jackson.databind.JsonNode node, Map<String, DeepvueGstDto.FilingEntry> map) {
        String rtntype = getFirstJsonText(node, "rtntype", "returnType", "return_type", "rtnType", "retType");
        String fy = getFirstJsonText(node, "finYear", "financialYear", "financial_year", "fy", "fin_year", "year");
        String taxp = getFirstJsonText(node, "period", "taxPeriod", "tax_period", "ret_prd", "taxPrd", "month");
        String dof = getFirstJsonText(node, "filingDate", "dateOfFiling", "date_of_filing", "dof", "filing_date", "date_of_filling");
        String status = getFirstJsonText(node, "status", "filing_status", "filingStatus");

        if (rtntype != null && taxp != null) {
            DeepvueGstDto.FilingEntry entry = new DeepvueGstDto.FilingEntry();
            entry.setReturnType(rtntype);
            entry.setFinancialYear(fy != null ? fy : "");
            entry.setTaxPeriod(taxp);
            entry.setDateOfFiling(dof);
            entry.setStatus(status);
            map.put(rtntype.toUpperCase() + "|" + entry.getFinancialYear() + "|" + taxp, entry);
        }
    }

    /**
     * Maps Deepvue API data payload fields onto an existing entity instance.
     */
    private String cleanTurnover(String raw) {
        if (raw == null || raw.isBlank())
            return "Below 1 Cr.";
        String cleaned = raw.replaceFirst("(?i)^slab:\\s*", "")
                .replaceFirst("(?i)^Rs\\.\\s*", "")
                .trim();
        return cleaned.isBlank() ? "Below 1 Cr." : cleaned;
    }

    private void mapApiDataToEntity(GstDetailsEntity entity, DeepvueGstDto.DataPayload data) {
        System.out.println("[GstFetchService] mapping GSTIN=" + entity.getGstin()
                + " aadhaar_validation=" + data.getAadhaarValidation()
                + " core_activity=" + data.getNatureOfCoreBusinessActivityDescription());
        entity.setTradeName(data.getBusinessName());
        entity.setLegalName(data.getLegalName());
        entity.setGstType(data.getConstitutionOfBusiness());
        entity.setGstStatus(data.getGstinStatus());
        entity.setAggregateTurnover(cleanTurnover(data.getAnnualTurnover()));
        entity.setPanNumber(data.getPanNumber());
        entity.setAadhaarValidation(data.getAadhaarValidation());
        entity.setCoreActivity(data.getNatureOfCoreBusinessActivityDescription());

        if (data.getDateOfRegistration() != null && !data.getDateOfRegistration().isBlank()
                && !data.getDateOfRegistration().startsWith("1800")) {
            LocalDate regDate = parseFlexibleDate(data.getDateOfRegistration());
            if (regDate != null) {
                entity.setRegistrationDate(regDate);
            }
        }

        if (data.getPromoters() != null && !data.getPromoters().isEmpty()) {
            entity.setPromoters(String.join(", ", data.getPromoters()).trim());
        }

        if (data.getContactDetails() != null && data.getContactDetails().getPrincipal() != null) {
            DeepvueGstDto.ContactEntry principal = data.getContactDetails().getPrincipal();
            entity.setMobile(principal.getMobile());
            entity.setEmail(principal.getEmail());
            entity.setAddress(principal.getAddress());
        }

        // Count filing delays using date-based rule (see GSTR_DELAY_COUNT_RULE.md)
        calculateDelayCounts(entity, data);
        applyTurnoverDelayReset(entity);
    }

    private void applyTurnoverDelayReset(GstDetailsEntity entity) {
        double turnoverCr = parseTurnoverCr(entity.getAggregateTurnover());
        if (turnoverCr < 3.0) {
            entity.setDelayCountGstr1(0);
            entity.setDelayCountGstr3b(0);
            entity.setDelayedMonthsGstr1(null);
            entity.setDelayedMonthsGstr3b(null);
        }
    }

    private double parseTurnoverCr(String raw) {
        if (raw == null || raw.isBlank()) return 0;
        boolean isLakhs = raw.toLowerCase().contains("lakh");
        String[] tokens = raw.replaceAll("[^0-9.]", " ").trim().split("\\s+");
        double sum = 0;
        int count = 0;
        for (String t : tokens) {
            if (t.isBlank()) continue;
            try {
                double val = Double.parseDouble(t);
                sum += isLakhs ? val / 100.0 : val;
                count++;
            } catch (NumberFormatException ignored) {}
        }
        return count > 0 ? sum / count : 0;
    }

    /**
     * Counts GSTR-1 and GSTR-3B delays for each month from Jan 2025
     * (or registration month, whichever is later) through last completed month.
     *
     * A month is a delay only when:
     * 1. Today is strictly after the due date for that return type, AND
     * 2. The return was either not found in filing_status OR was filed after the
     * due date.
     *
     * GSTR-1 due: 11th of following month.
     * GSTR-3B due: 21st of following month (25 Oct for September tax period).
     */
    private static final List<DateTimeFormatter> SUPPORTED_DATE_FORMATS = List.of(
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("dd/MM/yyyy"),
            DateTimeFormatter.ofPattern("d/M/yyyy"),
            DateTimeFormatter.ofPattern("dd-MM-yyyy"),
            DateTimeFormatter.ofPattern("d-M-yyyy"),
            DateTimeFormatter.ofPattern("yyyy/MM/dd"),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d MMM yyyy").toFormatter(Locale.ENGLISH),
            new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d-MMM-yyyy").toFormatter(Locale.ENGLISH)
    );

    public LocalDate parseFlexibleDate(String rawDate) {
        if (rawDate == null || rawDate.isBlank()) {
            return null;
        }
        String clean = rawDate.trim();
        if (clean.length() >= 10 && clean.charAt(4) == '-' && clean.charAt(7) == '-' && clean.contains("T")) {
            clean = clean.substring(0, 10);
        }
        for (DateTimeFormatter fmt : SUPPORTED_DATE_FORMATS) {
            try {
                return LocalDate.parse(clean, fmt);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private String normalizeFinYear(String fy) {
        if (fy == null) return "";
        String[] parts = fy.trim().split("-");
        if (parts.length == 2 && parts[0].length() == 4 && parts[1].length() == 2) {
            return parts[0] + "-" + parts[0].substring(0, 2) + parts[1];
        }
        return fy.trim();
    }

    private Integer parseMonthValue(String taxPeriod) {
        if (taxPeriod == null || taxPeriod.isBlank()) return null;
        String clean = taxPeriod.trim().toUpperCase(Locale.ENGLISH);
        if (clean.matches("(0?[1-9]|1[0-2])")) {
            return Integer.parseInt(clean);
        }
        try {
            return Month.valueOf(clean).getValue();
        } catch (IllegalArgumentException ignored) {
            for (Month m : Month.values()) {
                if (clean.startsWith(m.name().substring(0, 3))) {
                    return m.getValue();
                }
            }
            return null;
        }
    }

    private String buildFilingKey(String returnType, String finYear, String taxPeriod) {
        String cleanType = returnType != null
                ? returnType.replace("-", "").replaceAll("\\s+", "").toUpperCase(Locale.ENGLISH)
                : "";
        String cleanFy = normalizeFinYear(finYear);
        Integer monthVal = parseMonthValue(taxPeriod);
        String monthKey = monthVal != null
                ? Month.of(monthVal).getDisplayName(TextStyle.FULL, Locale.ENGLISH).toLowerCase(Locale.ENGLISH)
                : (taxPeriod != null ? taxPeriod.trim().toLowerCase(Locale.ENGLISH) : "");
        return cleanType + "|" + cleanFy + "|" + monthKey;
    }

    public YearMonth parseFilingMonth(String fy, String taxPeriod) {
        if (fy == null || taxPeriod == null) return null;
        try {
            String[] years = normalizeFinYear(fy).split("-");
            int year1 = Integer.parseInt(years[0]);
            int year2 = Integer.parseInt(years[1]);
            Integer month = parseMonthValue(taxPeriod);
            if (month == null) return null;
            int year = (month >= 4) ? year1 : year2;
            return YearMonth.of(year, month);
        } catch (Exception e) {
            return null;
        }
    }

    private void calculateDelayCounts(GstDetailsEntity entity, DeepvueGstDto.DataPayload data) {
        calculateDelayCounts(entity, data, LocalDate.now());
    }

    void calculateDelayCounts(GstDetailsEntity entity, DeepvueGstDto.DataPayload data, LocalDate today) {
        Map<String, DeepvueGstDto.FilingEntry> filingMap = new HashMap<>();
        YearMonth earliestFilingMonth = null;

        if (data.getFilingStatus() != null) {
            for (List<DeepvueGstDto.FilingEntry> group : data.getFilingStatus()) {
                if (group == null) continue;
                for (DeepvueGstDto.FilingEntry entry : group) {
                    if (entry == null) continue;
                    if (entry.getReturnType() != null) {
                        String key = buildFilingKey(entry.getReturnType(), entry.getFinancialYear(), entry.getTaxPeriod());
                        filingMap.put(key, entry);
                    }

                    YearMonth ym = parseFilingMonth(entry.getFinancialYear(), entry.getTaxPeriod());
                    if (ym != null && (earliestFilingMonth == null || ym.isBefore(earliestFilingMonth))) {
                        earliestFilingMonth = ym;
                    }
                }
            }
        }

        // latest month logic: if current date is 12 or later -> last month, else last to last month
        YearMonth latestMonth = (today.getDayOfMonth() >= 12)
                ? YearMonth.from(today).minusMonths(1)
                : YearMonth.from(today).minusMonths(2);

        YearMonth twelveMonthsBack = latestMonth.minusMonths(11);
        YearMonth start = (earliestFilingMonth != null && earliestFilingMonth.isAfter(twelveMonthsBack))
                ? earliestFilingMonth
                : twelveMonthsBack;

        int delayGstr1 = 0;
        int delayGstr3b = 0;
        List<String> delayedMonths1 = new ArrayList<>();
        List<String> delayedMonths3b = new ArrayList<>();

        for (YearMonth ym = start; !ym.isAfter(latestMonth); ym = ym.plusMonths(1)) {
            int month = ym.getMonthValue();
            int year = ym.getYear();

            String fy = (month >= 4)
                    ? year + "-" + (year + 1)
                    : (year - 1) + "-" + year;

            String taxPeriod = ym.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
            YearMonth nextYm = ym.plusMonths(1);

            // ── GSTR-1 ──────────────────────────────────────────────
            LocalDate gstr1Due = LocalDate.of(nextYm.getYear(), nextYm.getMonth(), 11);
            if (today.isAfter(gstr1Due)) {
                String key = buildFilingKey("GSTR1", fy, taxPeriod);
                DeepvueGstDto.FilingEntry entry = filingMap.get(key);
                if (entry == null || isFiledLate(entry, gstr1Due)) {
                    delayGstr1++;
                    delayedMonths1.add(ComplianceRetentionService.formatYearMonth(ym, today.getYear()));
                }
            }

            // ── GSTR-3B ─────────────────────────────────────────────
            // September tax period: due 25 Oct; all others: 21st of next month
            int gstr3bDay = (month == 9) ? 25 : 21;
            LocalDate gstr3bDue = LocalDate.of(nextYm.getYear(), nextYm.getMonth(), gstr3bDay);
            if (today.isAfter(gstr3bDue)) {
                String key = buildFilingKey("GSTR3B", fy, taxPeriod);
                DeepvueGstDto.FilingEntry entry = filingMap.get(key);
                if (entry == null || isFiledLate(entry, gstr3bDue)) {
                    delayGstr3b++;
                    delayedMonths3b.add(ComplianceRetentionService.formatYearMonth(ym, today.getYear()));
                }
            }
        }

        entity.setDelayCountGstr1(delayGstr1);
        entity.setDelayCountGstr3b(delayGstr3b);
        entity.setDelayedMonthsGstr1(delayedMonths1.isEmpty() ? null : String.join(", ", delayedMonths1));
        entity.setDelayedMonthsGstr3b(delayedMonths3b.isEmpty() ? null : String.join(", ", delayedMonths3b));
    }

    /**
     * Returns true if the entry's date_of_filing is missing, unparseable, or strictly after dueDate.
     */
    private boolean isFiledLate(DeepvueGstDto.FilingEntry entry, LocalDate dueDate) {
        LocalDate filedDate = parseFlexibleDate(entry.getDateOfFiling());
        return filedDate == null || filedDate.isAfter(dueDate);
    }
}
