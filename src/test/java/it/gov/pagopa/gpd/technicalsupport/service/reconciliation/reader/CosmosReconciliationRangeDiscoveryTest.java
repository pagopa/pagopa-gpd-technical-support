package it.gov.pagopa.gpd.technicalsupport.service.reconciliation.reader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.azure.cosmos.CosmosContainer;
import com.azure.cosmos.models.CosmosQueryRequestOptions;
import com.azure.cosmos.models.FeedResponse;
import com.azure.cosmos.models.SqlQuerySpec;
import com.azure.cosmos.util.CosmosPagedIterable;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class CosmosReconciliationRangeDiscoveryTest {

  private CosmosContainer container;
  private CosmosReconciliationRangeDiscovery discovery;
  private CosmosPagedIterable<String> results;

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    container = mock(CosmosContainer.class);
    discovery = new CosmosReconciliationRangeDiscovery(container);
    results = mock(CosmosPagedIterable.class);
  }

  @SuppressWarnings("unchecked")
  private void respond(List<String> ids, String nextToken) {
    FeedResponse<String> page = mock(FeedResponse.class);

    when(page.getResults()).thenReturn(ids);
    when(page.getContinuationToken()).thenReturn(nextToken);

    when(container.queryItems(
        any(SqlQuerySpec.class),
        any(CosmosQueryRequestOptions.class),
        eq(String.class)))
        .thenReturn(results);

    when(results.iterableByPage("previous", 10))
        .thenReturn(List.of(page));
  }

  @Test
  void readsOnePageWithEnvironmentFilterAndContinuation() {
    respond(List.of("execution-1"), "next");

    var page = discovery.readPage("dev", "previous", 10);

    assertThat(page.executionIds()).containsExactly("execution-1");
    assertThat(page.continuationToken()).isEqualTo("next");

    var query = ArgumentCaptor.forClass(SqlQuerySpec.class);

    verify(container).queryItems(
        query.capture(),
        any(CosmosQueryRequestOptions.class),
        eq(String.class));

    assertThat(query.getValue().getQueryText()).contains(
        "c.documentType = 'RANGE'",
        "c.environment = @environment",
        "c.status IN ('CREATED', 'RUNNING')");

    var parameters = query.getValue().getParameters();

    assertThat(parameters).hasSize(1);
    assertThat(parameters.get(0).getName()).isEqualTo("@environment");
    assertThat(parameters.get(0).getValue(String.class))
        .isEqualTo("dev");

    verify(results).iterableByPage("previous", 10);
  }

  @Test
  void preservesContinuationOnAnEmptyPage() {
    respond(List.of(), "next");

    var page = discovery.readPage("dev", "previous", 10);

    assertThat(page.executionIds()).isEmpty();
    assertThat(page.continuationToken()).isEqualTo("next");
  }

  @Test
  void returnsEndOfScanWhenThereAreNoPages() {
    when(container.queryItems(
        any(SqlQuerySpec.class),
        any(CosmosQueryRequestOptions.class),
        eq(String.class)))
        .thenReturn(results);

    when(results.iterableByPage(null, 10)).thenReturn(List.of());

    var page = discovery.readPage("dev", null, 10);

    assertThat(page.executionIds()).isEmpty();
    assertThat(page.continuationToken()).isNull();
  }

  @Test
  void propagatesQueryFailuresInsteadOfReportingAnEmptyQueue() {
    var failure = new IllegalStateException("Cosmos unavailable");

    when(container.queryItems(
        any(SqlQuerySpec.class),
        any(CosmosQueryRequestOptions.class),
        eq(String.class)))
        .thenThrow(failure);

    assertThatThrownBy(() -> discovery.readPage("dev", null, 10))
        .isSameAs(failure);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"DEV", "local", " "})
  void rejectsInvalidEnvironmentBeforeQuerying(String environment) {
    assertThatThrownBy(
        () -> discovery.readPage(environment, null, 10))
        .isInstanceOf(IllegalArgumentException.class);

    verifyNoInteractions(container);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -1, 101})
  void rejectsInvalidPageSizeBeforeQuerying(int pageSize) {
    assertThatThrownBy(
        () -> discovery.readPage("dev", null, pageSize))
        .isInstanceOf(IllegalArgumentException.class);

    verifyNoInteractions(container);
  }
}