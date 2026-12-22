package it.gov.pagopa.gpd.technicalsupport.worker;

import static it.gov.pagopa.gpd.technicalsupport.config.reconciliation.cosmos.CosmosBeanNames.RECONCILIATION_RANGE_RUNS_CONTAINER;
import static it.gov.pagopa.gpd.technicalsupport.config.reconciliation.cosmos.CosmosBeanNames.RECONCILIATION_RUNS_CONTAINER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.azure.cosmos.CosmosContainer;
import it.gov.pagopa.gpd.technicalsupport.client.gpd.GpdPayApiClient;
import it.gov.pagopa.gpd.technicalsupport.controller.PositionStatusReconciliationController;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeStopSignal;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.reader.CosmosReconciliationRangeDiscovery;
import java.time.Duration;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;

class ReconciliationRangePersistentBootstrapTest {
  private static final String PREFIX = ReconciliationRangeWorkerProperties.PREFIX + ".";

  @Test
  void buildsPersistentGraphWithoutStartingWork() {
    new ApplicationContextRunner()
        .withUserConfiguration(ReconciliationRangeWorkerConfiguration.class)
        .withInitializer(context -> context.getEnvironment()
            .setActiveProfiles(ReconciliationRangeWorkerProperties.PROFILE))
        .withBean(RECONCILIATION_RUNS_CONTAINER, CosmosContainer.class,
            () -> mock(CosmosContainer.class))
        .withBean(RECONCILIATION_RANGE_RUNS_CONTAINER, CosmosContainer.class,
            () -> mock(CosmosContainer.class))
        .withPropertyValues("reconciliation.cosmos.enabled=true",
            PREFIX + "environment=dev", PREFIX + "api-base-url=http://127.0.0.1:18080",
            PREFIX + "scan-interval=2s", PREFIX + "discovery-page-size=20")
        .run(context -> {
          assertThat(context).hasNotFailed()
              .hasSingleBean(ReconciliationRangeDispatcher.class)
              .hasSingleBean(CosmosReconciliationRangeDiscovery.class)
              .doesNotHaveBean(DataSource.class)
              .doesNotHaveBean(GpdPayApiClient.class)
              .doesNotHaveBean(PositionStatusReconciliationController.class);
          var properties = context.getBean(ReconciliationRangeWorkerProperties.class);
          assertThat(properties.getScanInterval()).isEqualTo(Duration.ofSeconds(2));
          assertThat(properties.getDiscoveryPageSize()).isEqualTo(20);
          verifyNoInteractions(context.getBean(RECONCILIATION_RANGE_RUNS_CONTAINER, CosmosContainer.class));
        });
  }

  @Test
  void launcherAlwaysRunsDispatcher() {
    var context = mock(ConfigurableApplicationContext.class);
    var dispatcher = mock(ReconciliationRangeDispatcher.class);
    var signal = new ReconciliationRangeStopSignal();
    when(context.getBean(ReconciliationRangeDispatcher.class)).thenReturn(dispatcher);

    int result = ReconciliationRangeWorkerLauncher.executeWorker(context, signal);

    assertThat(result).isZero();
    verify(dispatcher).run(signal);
  }

  @Test
  void dispatcherFailurePropagatesToLauncherErrorHandler() {
    var context = mock(ConfigurableApplicationContext.class);
    var failure = new IllegalStateException("Dispatcher unavailable");
    var signal = new ReconciliationRangeStopSignal();
    when(context.getBean(ReconciliationRangeDispatcher.class)).thenThrow(failure);

    assertThatThrownBy(() -> ReconciliationRangeWorkerLauncher.executeWorker(context, signal))
        .isSameAs(failure);
  }

  @Test
  void onlyTheExplicitArgumentSelectsWorkerMode() {
    assertThat(ReconciliationRangeWorkerLauncher.isWorkerMode(
        new String[] {ReconciliationRangeWorkerLauncher.MODE_ARGUMENT})).isTrue();
    assertThat(ReconciliationRangeWorkerLauncher.isWorkerMode(null)).isFalse();
    assertThat(ReconciliationRangeWorkerLauncher.isWorkerMode(new String[0])).isFalse();
    assertThat(ReconciliationRangeWorkerLauncher.isWorkerMode(
        new String[] {"--server.port=8080"})).isFalse();
  }
}