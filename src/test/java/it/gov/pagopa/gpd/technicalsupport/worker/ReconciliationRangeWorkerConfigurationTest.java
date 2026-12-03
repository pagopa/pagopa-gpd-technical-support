package it.gov.pagopa.gpd.technicalsupport.worker;

import static it.gov.pagopa.gpd.technicalsupport.config.reconciliation.cosmos.CosmosBeanNames.RECONCILIATION_RANGE_RUNS_CONTAINER;
import static it.gov.pagopa.gpd.technicalsupport.config.reconciliation.cosmos.CosmosBeanNames.RECONCILIATION_RUNS_CONTAINER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.azure.cosmos.CosmosContainer;
import it.gov.pagopa.gpd.technicalsupport.client.gpd.GpdPayApiClient;
import it.gov.pagopa.gpd.technicalsupport.controller.PositionStatusReconciliationController;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeWorker;
import java.time.Duration;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ReconciliationRangeWorkerConfigurationTest {
  private ApplicationContextRunner workerContext() {
    return new ApplicationContextRunner()
        .withUserConfiguration(ReconciliationRangeWorkerConfiguration.class)
        .withInitializer(context -> context.getEnvironment()
            .setActiveProfiles(ReconciliationRangeWorkerProperties.PROFILE))
        .withBean(RECONCILIATION_RUNS_CONTAINER, CosmosContainer.class, () -> mock(CosmosContainer.class))
        .withBean(RECONCILIATION_RANGE_RUNS_CONTAINER, CosmosContainer.class, () -> mock(CosmosContainer.class))
        .withPropertyValues("reconciliation.cosmos.enabled=true",
            "reconciliation.range.worker.execution-id=2ec4a982-9faa-4a24-a794-fc28c385ea56",
            "reconciliation.range.worker.environment=dev",
            "reconciliation.range.worker.api-base-url=http://127.0.0.1:18080",
            "reconciliation.range.worker.api-key=");
  }

  @Test
  void bindsSettingsAndBuildsWorkerWithoutWebOrPaymentProcessingDependencies() {
    workerContext().withPropertyValues("reconciliation.range.worker.poll-interval=5s",
        "reconciliation.range.worker.daily-timeout=10m").run(context -> {
          assertThat(context).hasNotFailed().hasSingleBean(ReconciliationRangeWorker.class)
              .hasSingleBean(ReconciliationRangeWorkerProcess.class)
              .doesNotHaveBean(DataSource.class).doesNotHaveBean(GpdPayApiClient.class)
              .doesNotHaveBean(PositionStatusReconciliationController.class);
          var properties = context.getBean(ReconciliationRangeWorkerProperties.class);
          assertThat(properties.getExecutionId())
              .isEqualTo(UUID.fromString("2ec4a982-9faa-4a24-a794-fc28c385ea56"));
          assertThat(properties.getPollInterval()).isEqualTo(Duration.ofSeconds(5));
          assertThat(properties.getDailyTimeout()).isEqualTo(Duration.ofMinutes(10));
          assertThat(properties.getRequestTimeout()).isEqualTo(Duration.ofSeconds(15));
        });
  }

  @Test
  void workerConfigurationIsInactiveInTheNormalApplicationProfile() {
    new ApplicationContextRunner().withUserConfiguration(ReconciliationRangeWorkerConfiguration.class,
        ReconciliationRangeWorkerBootstrapConfiguration.class).run(context ->
            assertThat(context).hasNotFailed().doesNotHaveBean(ReconciliationRangeWorker.class)
                .doesNotHaveBean(ReconciliationRangeWorkerProperties.class));
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "execution-id=", "environment=", "api-base-url=",
      "environment=local", "environment=DEV", "environment=unknown",
      "poll-interval=0s", "poll-interval=31s", "daily-timeout=0s",
      "connect-timeout=0s", "request-timeout=120s", "shutdown-grace=0s",
      "execution-id=invalid", "api-base-url=ftp://localhost"
  })
  void invalidOrMissingSettingPreventsStartup(String setting) {
    workerContext().withPropertyValues("reconciliation.range.worker." + setting)
        .run(context -> assertThat(context).hasFailed());
  }
}
