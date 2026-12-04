package uk.gov.hmcts.darts.audio.service;

import com.azure.core.util.BinaryData;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobServiceClientBuilder;
import jakarta.persistence.EntityManagerFactory;
import nl.altindag.log.LogCaptor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import uk.gov.hmcts.darts.audio.service.impl.FindFilesFromCvpOrCarServiceImpl;
import uk.gov.hmcts.darts.common.datamanagement.component.DataManagementAzureClientFactory;
import uk.gov.hmcts.darts.common.datamanagement.component.impl.DataManagementAzureClientFactoryImpl;
import uk.gov.hmcts.darts.common.entity.JobLastSuccessfulRunTimeEntity;
import uk.gov.hmcts.darts.common.repository.ExternalAudioFileToIngestRepository;
import uk.gov.hmcts.darts.common.repository.JobLastSuccessfulRunTimeRepository;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * Opt-in end-to-end tests using local Azurite and localhost:5432/darts.
 * Uses only the two discovery tables. Existing data is preserved; test rows and containers are removed.
 */
@EnabledIfEnvironmentVariable(named = "AZURITE_TEST_CONNECTION_STRING", matches = ".+")
@SpringJUnitConfig(FindFilesFromCvpLocalIntTest.LocalConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Execution(ExecutionMode.SAME_THREAD)
class FindFilesFromCvpLocalIntTest {
    private static final String FILE_TABLE = "darts.external_audio_file_to_ingest_from_blob_store";
    private static final String RUN_TABLE = "darts.job_last_successful_run_time";
    @Autowired
    private FindFilesFromCvpOrCarService service;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private Clock clock;
    @MockitoSpyBean
    private ExternalAudioFileToIngestRepository fileRepository;
    @MockitoSpyBean
    private JobLastSuccessfulRunTimeRepository runRepository;
    private BlobContainerClient container;
    private String account;
    private String job;
    private String urlPrefix;
    private Instant previous;
    private Instant runStart;
    private boolean createdFilesTable;
    private boolean createdRunTable;

    @BeforeAll
    void prepareMissingTables() throws SQLException {
        createdRunTable = createIfMissing(RUN_TABLE, "V1_525__create_job_last_successful_run_time.sql");
        createdFilesTable = createIfMissing(FILE_TABLE, "V1_528__create_external_audio_file_to_ingest_from_blob_store.sql");
    }

    @AfterAll
    void removeOnlyTablesCreatedByTests() {
        if (createdFilesTable) {
            jdbc.execute("DROP TABLE darts.external_audio_file_to_ingest_from_blob_store");
        }
        if (createdRunTable) {
            jdbc.execute("DROP TABLE darts.job_last_successful_run_time");
        }
    }

    @BeforeEach
    void setUp() {
        var storage = new BlobServiceClientBuilder().connectionString(System.getenv("AZURITE_TEST_CONNECTION_STRING")).buildClient();
        account = storage.getAccountName();
        container = storage.createBlobContainer("cvp-db-it-" + UUID.randomUUID());
        urlPrefix = container.getBlobContainerUrl() + "/";
        job = "cvp-db-it-" + UUID.randomUUID();
        previous = LocalDate.now(ZoneOffset.UTC).minusDays(2).atStartOfDay().toInstant(ZoneOffset.UTC);
        jdbc.update("INSERT INTO darts.job_last_successful_run_time VALUES (?, ?)", job, previous.atOffset(ZoneOffset.UTC));
    }

    @AfterEach
    void cleanUpOwnData() {
        jdbc.update("DELETE FROM darts.external_audio_file_to_ingest_from_blob_store WHERE starts_with(source_full_filepath, ?)", urlPrefix);
        jdbc.update("DELETE FROM darts.job_last_successful_run_time WHERE job_name = ?", job);
        container.deleteIfExists();
    }

    @Test
    void findFiles_storePaginatedPathsAndAdvanceTimestamp_filesAcrossDateFolders() {
        List<String> names = uploadFiles(8);
        setRunStart(names);

        service.findFiles(account, container.getBlobContainerName(), job, 2);

        assertThat(paths()).containsExactlyInAnyOrderElementsOf(names.stream().map(name -> container.getBlobClient(name).getBlobUrl()).toList());
        assertThat(jdbc.queryForList("SELECT ingestion_status FROM darts.external_audio_file_to_ingest_from_blob_store "
                                        + "WHERE starts_with(source_full_filepath, ?)", String.class, urlPrefix)).containsOnly("NEW").hasSize(8);
        for (String name : names) {
            Instant modified = container.getBlobClient(name).getProperties().getLastModified().toInstant();
            Instant stored = jdbc.queryForObject("SELECT source_last_modified_ts_utc FROM darts.external_audio_file_to_ingest_from_blob_store "
                                                    + "WHERE source_full_filepath = ?", (row, index) -> row.getTimestamp(1).toInstant(),
                                                container.getBlobClient(name).getBlobUrl());
            assertThat(stored).isEqualTo(modified);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM darts.external_audio_file_to_ingest_from_blob_store "
                                          + "WHERE starts_with(source_full_filepath, ?) AND created_ts_utc IS NOT NULL "
                                          + "AND claim_owner IS NULL AND claimed_at_utc IS NULL AND error IS NULL", Long.class, urlPrefix)).isEqualTo(8);
        assertThat(lastRun()).isEqualTo(runStart);
    }

    @Test
    void findFiles_skipDuplicatesAndPreserveStatus_overlappingRun() {
        List<String> names = uploadFiles(3);
        setRunStart(names);
        service.findFiles(account, container.getBlobContainerName(), job, 2);
        jdbc.update("UPDATE darts.external_audio_file_to_ingest_from_blob_store SET ingestion_status = 'FAILED', error = 'keep' "
                        + "WHERE starts_with(source_full_filepath, ?)", urlPrefix);
        jdbc.update("UPDATE darts.job_last_successful_run_time SET last_successful_run_timestamp_utc = ? WHERE job_name = ?",
                    previous.atOffset(ZoneOffset.UTC), job);

        try (LogCaptor logs = LogCaptor.forClass(FindFilesFromCvpOrCarServiceImpl.class)) {
            logs.setLogLevelToInfo();
            service.findFiles(account, container.getBlobContainerName(), job, 2);
            assertThat(logs.getInfoLogs()).contains("Job " + job + " successfully recorded 0 new audio files");
        }
        assertThat(paths()).hasSize(3);
        assertThat(jdbc.queryForList("SELECT error FROM darts.external_audio_file_to_ingest_from_blob_store "
                                        + "WHERE starts_with(source_full_filepath, ?)", String.class, urlPrefix)).containsOnly("keep");
        assertThat(lastRun()).isEqualTo(runStart);
    }

    @Test
    void findFiles_createTimestampAndReadAllFolders_firstRun() {
        List<String> names = uploadFiles(3);
        setRunStart(names);
        jdbc.update("DELETE FROM darts.job_last_successful_run_time WHERE job_name = ?", job);

        service.findFiles(account, container.getBlobContainerName(), job, 1);

        assertThat(paths()).hasSize(3);
        assertThat(lastRun()).isEqualTo(runStart);
    }

    @Test
    void findFiles_rollbackEarlierPagesAndKeepTimestamp_secondInsertFails() {
        List<String> names = uploadFiles(6);
        setRunStart(names);
        AtomicInteger calls = new AtomicInteger();
        final int failingInsert = 2;
        doAnswer(invocation -> {
            if (calls.incrementAndGet() == failingInsert) {
                throw new IllegalStateException("Simulated second-page insert failure");
            }
            return invocation.callRealMethod();
        }).when(fileRepository).insertNewFiles(any());

        assertThatThrownBy(() -> service.findFiles(account, container.getBlobContainerName(), job, 1))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("second-page");

        assertThat(calls.get()).isEqualTo(2);
        assertThat(paths()).isEmpty();
        assertThat(lastRun()).isEqualTo(previous);
    }

    @Test
    void findFiles_rollbackAllInserts_timestampSaveFails() {
        List<String> names = uploadFiles(3);
        setRunStart(names);
        doThrow(new IllegalStateException("Timestamp save failed")).when(runRepository).saveAndFlush(any());

        assertThatThrownBy(() -> service.findFiles(account, container.getBlobContainerName(), job, 2))
            .isInstanceOf(IllegalStateException.class).hasMessage("Timestamp save failed");

        assertThat(paths()).isEmpty();
        assertThat(lastRun()).isEqualTo(previous);
    }

    @Test
    void findFiles_keepTimestampAndLogReason_missingContainer() {
        container.delete();
        when(clock.instant()).thenReturn(Instant.now());
        try (LogCaptor logs = LogCaptor.forClass(FindFilesFromCvpOrCarServiceImpl.class)) {
            assertThatThrownBy(() -> service.findFiles(account, container.getBlobContainerName(), job, 2)).isInstanceOf(RuntimeException.class);
            assertThat(logs.getErrorLogs()).anySatisfy(message -> assertThat(message).contains(job, "failed"));
        }
        assertThat(paths()).isEmpty();
        assertThat(lastRun()).isEqualTo(previous);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void findFiles_applyTimestampBoundary_uploadedFile(boolean lowerBoundary) {
        String name = uploadFiles(1).getFirst();
        Instant modified = container.getBlobClient(name).getProperties().getLastModified().toInstant();
        if (lowerBoundary) {
            jdbc.update("UPDATE darts.job_last_successful_run_time SET last_successful_run_timestamp_utc = ? WHERE job_name = ?",
                        modified.atOffset(ZoneOffset.UTC), job);
        }
        runStart = lowerBoundary ? modified.plusSeconds(1) : modified;
        when(clock.instant()).thenReturn(runStart);

        service.findFiles(account, container.getBlobContainerName(), job, 2);

        assertThat(paths()).hasSize(lowerBoundary ? 1 : 0);
        assertThat(lastRun()).isEqualTo(runStart);
    }

    @Test
    void findFiles_advanceTimestamp_emptyContainer() {
        runStart = Instant.now();
        // PostgreSQL stores microseconds; choose whole seconds for an exact comparison.
        runStart = runStart.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        when(clock.instant()).thenReturn(runStart);

        service.findFiles(account, container.getBlobContainerName(), job, 2);

        assertThat(paths()).isEmpty();
        assertThat(lastRun()).isEqualTo(runStart);
    }

    @Test
    void findFiles_leaveTimestampAbsent_firstRunFails() {
        jdbc.update("DELETE FROM darts.job_last_successful_run_time WHERE job_name = ?", job);
        container.delete();
        when(clock.instant()).thenReturn(Instant.now());

        assertThatThrownBy(() -> service.findFiles(account, container.getBlobContainerName(), job, 2)).isInstanceOf(RuntimeException.class);

        assertThat(paths()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM darts.job_last_successful_run_time WHERE job_name = ?", Long.class, job)).isZero();
    }

    private boolean createIfMissing(String table, String migration) throws SQLException {
        if (jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, table)) {
            return false;
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setSchema("darts");
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/common/" + migration)).populate(connection);
        }
        return true;
    }

    private List<String> uploadFiles(int count) {
        List<String> names = new ArrayList<>();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        for (int index = 0; index < count; index++) {
            String path = today.minusDays(index % 3).format(DateTimeFormatter.ofPattern("uuuu/MM/dd/")) + "COURT/" + UUID.randomUUID() + ".mp4";
            container.getBlobClient(path).upload(BinaryData.fromString("local database test"));
            names.add(path);
        }
        return names;
    }

    private void setRunStart(List<String> names) {
        runStart = names.stream().map(name -> container.getBlobClient(name).getProperties().getLastModified().toInstant())
            .max(Instant::compareTo).orElseThrow().plusSeconds(1);
        when(clock.instant()).thenReturn(runStart);
    }

    private List<String> paths() {
        return jdbc.queryForList("SELECT source_full_filepath FROM darts.external_audio_file_to_ingest_from_blob_store "
                                    + "WHERE starts_with(source_full_filepath, ?)", String.class, urlPrefix);
    }

    private Instant lastRun() {
        return jdbc.queryForObject("SELECT last_successful_run_timestamp_utc FROM darts.job_last_successful_run_time WHERE job_name = ?",
                                   (row, index) -> row.getTimestamp(1).toInstant(), job);
    }

    @Configuration
    @EnableTransactionManagement
    @Import({FindFilesFromCvpOrCarServiceImpl.class, AudioBlobPageReader.class, AudioBlobClientProvider.class,
        ExternalAudioFileToIngestRepository.class})
    static class LocalConfiguration {
        @Bean
        DataSource dataSource() {
            var source = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:5432/darts", "darts",
                                                    System.getenv().getOrDefault("LOCAL_TEST_DB_PASSWORD", "darts"));
            source.setDriverClassName("org.postgresql.Driver");
            return source;
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setManagedTypes(PersistenceManagedTypes.of(JobLastSuccessfulRunTimeEntity.class.getName()));
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none", "hibernate.default_schema", "darts"));
            return factory;
        }

        @Bean
        JobLastSuccessfulRunTimeRepository jobLastSuccessfulRunTimeRepository(EntityManagerFactory factory) {
            return new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(factory))
                .getRepository(JobLastSuccessfulRunTimeRepository.class);
        }

        @Bean
        JpaTransactionManager transactionManager(EntityManagerFactory factory) {
            return new JpaTransactionManager(factory);
        }

        @Bean
        DataManagementAzureClientFactory clientFactory() {
            var factory = spy(new DataManagementAzureClientFactoryImpl());
            var localClient = new BlobServiceClientBuilder()
                .connectionString(System.getenv("AZURITE_TEST_CONNECTION_STRING")).buildClient();
            // Azurite cannot authenticate Azure identities. Substitute only the authenticated client in this test context.
            doReturn(localClient).when(factory).getBlobServiceClientWithManagedIdentity(localClient.getAccountName());
            return factory;
        }

        @Bean
        Clock clock() {
            return mock(Clock.class);
        }
    }
}
