package it.gov.pagopa.gpd.technicalsupport.worker;

import it.gov.pagopa.gpd.technicalsupport.config.reconciliation.cosmos.ReconciliationCosmosConfig;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile(ReconciliationRangeWorkerProperties.PROFILE)
@Import({ReconciliationRangeWorkerConfiguration.class, ReconciliationCosmosConfig.class})
public class ReconciliationRangeWorkerBootstrapConfiguration {}
