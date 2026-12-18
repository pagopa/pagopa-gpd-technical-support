package it.gov.pagopa.gpd.technicalsupport.model.reconciliation;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import it.gov.pagopa.gpd.technicalsupport.model.gpd.ServiceType;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.cosmos.ReconciliationRangeDocument;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Public progress snapshot; Cosmos metadata, dispatch details and lease ownership stay internal. */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record ReconciliationRangeResponse(
    @Schema(format = "uuid") String executionId,
    @Schema(allowableValues = {"dev", "uat", "prod"}) String environment,
    @Schema(format = "date") String from,
    @Schema(format = "date") String to,
    @ArraySchema(schema = @Schema(implementation = ServiceType.class)) List<String> serviceTypes,
    @Schema(allowableValues = {"CREATED", "RUNNING", "COMPLETED", "FAILED", "BLOCKED", "PAUSED"})
    String status,
    @Schema(format = "date", nullable = true) String currentDay,
    int totalDays,
    int completedDays,
    int remainingDays,
    @Schema(format = "date-time") String createdAt,
    @Schema(format = "date-time") String updatedAt,
    @Schema(format = "date-time", nullable = true) String completedAt,
    Map<String, Object> lastError) {

  public static ReconciliationRangeResponse fromDocument(ReconciliationRangeDocument document) {
    return new ReconciliationRangeResponse(
        document.executionId(), document.environment(), document.from(), document.to(),
        List.copyOf(document.serviceTypes()), document.status(), document.currentDay(),
        document.totalDays(), document.completedDays(), document.remainingDays(),
        document.createdAt(), document.updatedAt(), document.completedAt(),
        document.lastError() == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(document.lastError())));
  }
}
