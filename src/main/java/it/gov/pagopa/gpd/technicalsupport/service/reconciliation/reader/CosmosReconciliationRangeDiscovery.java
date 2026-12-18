package it.gov.pagopa.gpd.technicalsupport.service.reconciliation.reader;

import static it.gov.pagopa.gpd.technicalsupport.config.reconciliation.cosmos.CosmosBeanNames.RECONCILIATION_RANGE_RUNS_CONTAINER;

import com.azure.cosmos.CosmosContainer;
import com.azure.cosmos.models.CosmosQueryRequestOptions;
import com.azure.cosmos.models.SqlParameter;
import com.azure.cosmos.models.SqlQuerySpec;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;

public class CosmosReconciliationRangeDiscovery {

  private static final Set<String> ENVIRONMENTS =
      Set.of("dev", "uat", "prod");

  private static final String QUERY = """
      SELECT VALUE c.executionId FROM c
      WHERE c.documentType = 'RANGE'
        AND c.environment = @environment
        AND c.status IN ('CREATED', 'RUNNING')
      """;

  private final CosmosContainer container;

  public CosmosReconciliationRangeDiscovery(
      @Qualifier(RECONCILIATION_RANGE_RUNS_CONTAINER)
      CosmosContainer container) {
    this.container = container;
  }

  public Page readPage(
      String environment, String continuationToken, int pageSize) {

    if (environment == null || !ENVIRONMENTS.contains(environment)) {
      throw new IllegalArgumentException(
          "Environment must be dev, uat or prod");
    }

    if (pageSize < 1 || pageSize > 100) {
      throw new IllegalArgumentException(
          "Discovery page size must be between 1 and 100");
    }

    var query = new SqlQuerySpec(
        QUERY,
        List.of(new SqlParameter("@environment", environment)));

    var options = new CosmosQueryRequestOptions()
        .setMaxDegreeOfParallelism(1);

    var pages = container.queryItems(query, options, String.class)
        .iterableByPage(continuationToken, pageSize)
        .iterator();

    if (!pages.hasNext()) {
      return new Page(List.of(), null);
    }

    var page = pages.next();

    return new Page(
        page.getResults(),
        page.getContinuationToken());
  }

  public record Page(
      List<String> executionIds,
      String continuationToken) {

    public Page {
      executionIds = List.copyOf(executionIds);
    }
  }
}