package it.gov.pagopa.gpd.technicalsupport.worker;

import static it.gov.pagopa.gpd.technicalsupport.config.reconciliation.cosmos.CosmosBeanNames.RECONCILIATION_RANGE_RUNS_CONTAINER;

import com.azure.cosmos.CosmosContainer;
import it.gov.pagopa.gpd.technicalsupport.client.reconciliation.ReconciliationDailyApiClient;
import it.gov.pagopa.gpd.technicalsupport.config.reconciliation.ReconciliationClockConfig;
import it.gov.pagopa.gpd.technicalsupport.config.reconciliation.ReconciliationProperties;
import it.gov.pagopa.gpd.technicalsupport.config.reconciliation.cosmos.ReconciliationCosmosProperties;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeCheckpoint;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeDispatch;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeIdentity;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeLease;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeLifecycle;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeOrchestrator;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeValidator;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeWorker;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.key.ReconciliationKeyBuilder;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.mapper.ReconciliationDailyRunDocumentMapper;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.mapper.ReconciliationRangeDocumentFactory;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.reader.CosmosReconciliationDailyRunReader;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.reader.CosmosReconciliationRangeDiscovery;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeCheckpointStore;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.store.cosmos.CosmosReconciliationRangeStore;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;

/** Isolated persistent worker graph; no web server or payment-processing dependencies. */
@Configuration(proxyBeanMethods = false)
@Profile(ReconciliationRangeWorkerProperties.PROFILE)
@EnableConfigurationProperties({ReconciliationRangeWorkerProperties.class,
    ReconciliationProperties.class, ReconciliationCosmosProperties.class})
@Import({ReconciliationClockConfig.class, ReconciliationRangeIdentity.class,
    ReconciliationRangeValidator.class, ReconciliationRangeDocumentFactory.class,
    CosmosReconciliationRangeStore.class, ReconciliationRangeLease.class,
    ReconciliationRangeDispatch.class, ReconciliationRangeLifecycle.class,
    CosmosReconciliationRangeCheckpointStore.class, ReconciliationRangeCheckpoint.class,
    ReconciliationKeyBuilder.class, ReconciliationDailyRunDocumentMapper.class,
    CosmosReconciliationDailyRunReader.class})
public class ReconciliationRangeWorkerConfiguration {
  private final ReconciliationRangeWorkerProperties properties;

  public ReconciliationRangeWorkerConfiguration(ReconciliationRangeWorkerProperties properties) {
    properties.validate();
    this.properties = properties;
  }

  @Bean
  ReconciliationDailyApiClient reconciliationDailyApiClient() {
    String key = properties.getApiKey();
    return new ReconciliationDailyApiClient(properties.getApiBaseUrl(), key != null && key.isEmpty() ? null : key,
        properties.getConnectTimeout(), properties.getRequestTimeout());
  }

  @Bean
  ReconciliationRangeOrchestrator reconciliationRangeOrchestrator(
      ReconciliationRangeLifecycle lifecycle, ReconciliationRangeDispatch dispatch,
      CosmosReconciliationDailyRunReader reader, ReconciliationDailyApiClient api,
      ReconciliationRangeCheckpoint checkpoints, Clock clock) {
    return new ReconciliationRangeOrchestrator(lifecycle, dispatch, reader, api,
        checkpoints, clock, properties.getDailyTimeout());
  }

  @Bean
  ReconciliationRangeWorker reconciliationRangeWorker(
      CosmosReconciliationRangeStore store, ReconciliationRangeLease lease,
      ReconciliationRangeOrchestrator orchestrator) {
    return new ReconciliationRangeWorker(store, lease, orchestrator, properties.getPollInterval());
  }

  @Bean
  CosmosReconciliationRangeDiscovery reconciliationRangeDiscovery(
      @Qualifier(RECONCILIATION_RANGE_RUNS_CONTAINER)
      CosmosContainer container) {

    return new CosmosReconciliationRangeDiscovery(container);
  }

  @Bean
  ReconciliationRangeDispatcher reconciliationRangeDispatcher(
      CosmosReconciliationRangeDiscovery discovery,
      CosmosReconciliationRangeStore store,
      ReconciliationRangeWorker worker) {

    return new ReconciliationRangeDispatcher(
        properties.getEnvironment(),
        discovery,
        store,
        worker,
        properties.getScanInterval(),
        properties.getDiscoveryPageSize());
  }
}
