package com.company.grc;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.server.Compression;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.server.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.util.unit.DataSize;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.TimeZone;

@SpringBootApplication
@EnableScheduling
@EnableAsync
public class GrcApplication {

    public static void main(String[] args) {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
        SpringApplication.run(GrcApplication.class, args);
    }

    @PostConstruct
    void initTimezone() {
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
        System.out.println("[GrcApplication] JVM timezone set to: " + TimeZone.getDefault().getID());
    }

    public static RestTemplate createRestTemplateWithTimeouts(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return new RestTemplate(factory);
    }

    @Bean
    @Primary
    public RestTemplate restTemplate() {
        return createRestTemplateWithTimeouts(15_000, 120_000); // 120s read timeout for AI ops
    }

    @Bean(name = "externalApiRestTemplate")
    public RestTemplate externalApiRestTemplate() {
        return createRestTemplateWithTimeouts(10_000, 20_000);  // 10s connect / 20s read for RPACPC & Deepvue
    }

    @Bean
    public WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> compressionCustomizer() {
        return factory -> {
            Compression compression = new Compression();
            compression.setEnabled(true);
            compression.setMinResponseSize(DataSize.ofBytes(1024));
            compression.setMimeTypes(new String[]{
                    "application/json", "application/xml", "text/html",
                    "text/xml", "text/plain", "application/javascript", "text/css"
            });
            factory.setCompression(compression);
        };
    }

    @Bean
    public ApplicationRunner databaseMigrationRunner(
            JdbcTemplate jdbcTemplate,
            com.company.grc.service.GrcCalculationService grcCalculationService) {
        return args -> {
            try {
                System.out.println("[GrcApplication] Verifying database schema for recent manual migrations...");
                jdbcTemplate.setQueryTimeout(5);

                // Only acquire DDL locks if column/table does not already exist in catalog metadata
                Integer hasIsTrashed = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = 'public' AND table_name = 'gst_details' AND column_name = 'is_trashed'",
                        Integer.class);
                if (hasIsTrashed == null || hasIsTrashed == 0) {
                    jdbcTemplate.execute("ALTER TABLE gst_details ADD COLUMN IF NOT EXISTS is_trashed BOOLEAN DEFAULT FALSE;");
                }

                // Allow PAN-only records in msme_details where GSTIN is not provided
                try {
                    String msmeGstinNullable = jdbcTemplate.queryForObject(
                            "SELECT is_nullable FROM information_schema.columns WHERE table_schema = 'public' AND table_name = 'msme_details' AND column_name = 'gstin'",
                            String.class);
                    if ("NO".equalsIgnoreCase(msmeGstinNullable)) {
                        jdbcTemplate.execute("ALTER TABLE msme_details ALTER COLUMN gstin DROP NOT NULL;");
                    }
                } catch (Exception ignored) {}

                // Part 2: Create clients and client_vendor_mappings tables if missing
                Integer clientsExists = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'clients'",
                        Integer.class);
                if (clientsExists == null || clientsExists == 0) {
                    jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS clients (" +
                            "id BIGSERIAL PRIMARY KEY, " +
                            "client_gstin VARCHAR(15) UNIQUE NOT NULL, " +
                            "client_name VARCHAR(255) NOT NULL, " +
                            "logo_data TEXT, " +
                            "logo_content_type VARCHAR(50), " +
                            "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                            "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP);");
                }

                Integer cvmExists = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'client_vendor_mappings'",
                        Integer.class);
                if (cvmExists == null || cvmExists == 0) {
                    jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS client_vendor_mappings (" +
                            "id BIGSERIAL PRIMARY KEY, " +
                            "client_id BIGINT NOT NULL REFERENCES clients(id) ON DELETE CASCADE, " +
                            "vendor_gstin VARCHAR(15) NOT NULL, " +
                            "mapped_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                            "CONSTRAINT uq_client_vendor UNIQUE (client_id, vendor_gstin));");
                    jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cvm_client_id ON client_vendor_mappings(client_id);");
                    jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cvm_vendor_gstin ON client_vendor_mappings(vendor_gstin);");
                } else {
                    try {
                        Integer legacyConstraintCount = jdbcTemplate.queryForObject(
                                "SELECT COUNT(*) FROM pg_constraint WHERE conname = 'uq_vendor_gstin'",
                                Integer.class);
                        Integer compositeConstraintCount = jdbcTemplate.queryForObject(
                                "SELECT COUNT(*) FROM pg_constraint WHERE conname = 'uq_client_vendor' AND conrelid = 'client_vendor_mappings'::regclass",
                                Integer.class);
                        if ((legacyConstraintCount != null && legacyConstraintCount > 0)
                                || (compositeConstraintCount == null || compositeConstraintCount == 0)) {
                            jdbcTemplate.execute("ALTER TABLE client_vendor_mappings DROP CONSTRAINT IF EXISTS uq_vendor_gstin;");
                            jdbcTemplate.execute("DROP INDEX IF EXISTS uq_vendor_gstin;");
                            jdbcTemplate.execute("DELETE FROM client_vendor_mappings a USING client_vendor_mappings b WHERE a.id < b.id AND a.client_id = b.client_id AND a.vendor_gstin = b.vendor_gstin;");
                            jdbcTemplate.execute("DO $$ BEGIN " +
                                    "IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'uq_client_vendor' AND conrelid = 'client_vendor_mappings'::regclass) THEN " +
                                    "ALTER TABLE client_vendor_mappings ADD CONSTRAINT uq_client_vendor UNIQUE (client_id, vendor_gstin); " +
                                    "END IF; END $$;");
                        }
                    } catch (Exception ex) {
                        System.err.println("[GrcApplication] uq_client_vendor migration notice: " + ex.getMessage());
                    }
                }

                // Part 3: Persistent client logos mapped by GSTIN
                try {
                    Integer clientLogosExists = jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'client_logos'",
                            Integer.class);
                    if (clientLogosExists == null || clientLogosExists == 0) {
                        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS client_logos (" +
                                "id BIGSERIAL PRIMARY KEY, " +
                                "gstin VARCHAR(15) UNIQUE NOT NULL, " +
                                "client_name VARCHAR(255), " +
                                "logo_data TEXT NOT NULL, " +
                                "logo_content_type VARCHAR(50) NOT NULL, " +
                                "created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                                "updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP);");
                        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_client_logos_gstin ON client_logos(gstin);");
                        jdbcTemplate.execute("INSERT INTO client_logos (gstin, client_name, logo_data, logo_content_type, created_at, updated_at) " +
                                "SELECT UPPER(TRIM(client_gstin)), client_name, logo_data, logo_content_type, created_at, updated_at " +
                                "FROM clients WHERE logo_data IS NOT NULL AND TRIM(logo_data) != '' " +
                                "ON CONFLICT (gstin) DO UPDATE " +
                                "SET logo_data = EXCLUDED.logo_data, logo_content_type = EXCLUDED.logo_content_type, updated_at = CURRENT_TIMESTAMP;");
                    }
                } catch (Exception ex) {
                    System.err.println("[GrcApplication] client_logos migration notice: " + ex.getMessage());
                }

                // Part 4: Ensure external_api_hit_logs table exists even if Flyway is skipped
                try {
                    Integer hitLogsExists = jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = 'public' AND table_name = 'external_api_hit_logs'",
                            Integer.class);
                    if (hitLogsExists == null || hitLogsExists == 0) {
                        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS external_api_hit_logs (" +
                                "id BIGSERIAL PRIMARY KEY, " +
                                "api_type VARCHAR(40) NOT NULL, " +
                                "provider VARCHAR(30) NOT NULL, " +
                                "endpoint VARCHAR(150), " +
                                "identifier VARCHAR(30), " +
                                "call_date DATE NOT NULL, " +
                                "called_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, " +
                                "http_status INT, " +
                                "success BOOLEAN NOT NULL DEFAULT FALSE, " +
                                "latency_ms BIGINT, " +
                                "error_message TEXT);");
                        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_ext_api_hit_logs_call_date ON external_api_hit_logs(call_date);");
                        jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_ext_api_hit_logs_date_type ON external_api_hit_logs(call_date, api_type);");
                    }
                } catch (Exception ex) {
                    System.err.println("[GrcApplication] external_api_hit_logs migration notice: " + ex.getMessage());
                }

                System.out.println("[GrcApplication] Database schema verification successful.");
                java.util.concurrent.CompletableFuture.runAsync(grcCalculationService::warmDetailsCache);
            } catch (Exception e) {
                System.err.println("[GrcApplication] Failed to run manual database migration: " + e.getMessage());
            } finally {
                jdbcTemplate.setQueryTimeout(-1);
            }
        };
    }
}
