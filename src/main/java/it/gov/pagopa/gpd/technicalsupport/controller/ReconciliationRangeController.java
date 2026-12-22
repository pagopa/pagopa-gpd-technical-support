package it.gov.pagopa.gpd.technicalsupport.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import it.gov.pagopa.gpd.technicalsupport.model.ProblemJson;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeRequest;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeResponse;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeService;
import jakarta.validation.Valid;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "reconciliation.cosmos", name = "enabled", havingValue = "true")
public class ReconciliationRangeController {
  private static final String BASE_PATH = "/internal/position-status-reconciliation/ranges";
  private final ReconciliationRangeService service;

  @Operation(operationId = "createReconciliationRange",
      summary = "Create or retrieve a reconciliation range",
      description = "Persists the range for discovery by the persistent worker. Repeat the same "
          + "Idempotency-Key and parameters to retrieve its current state without restarting it. "
          + "Reusing the key with different parameters returns 409. Daily submissions use force=false.")
  @ApiResponse(responseCode = "202", description = "Range persisted or existing range returned",
      headers = @Header(name = "Location", description = "Relative URI resolved against the POST request URI",
          schema = @Schema(type = "string", format = "uri-reference")))
  @ApiResponse(responseCode = "400", description = "Invalid request or Idempotency-Key",
      content = @Content(schema = @Schema(implementation = ProblemJson.class)))
  @ApiResponse(responseCode = "409", description = "Idempotency-Key already used with different parameters",
      content = @Content(schema = @Schema(implementation = ProblemJson.class)))
  @PostMapping(value = BASE_PATH, consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<ReconciliationRangeResponse> create(
      @Parameter(description = "Stable key for one range; reuse for retries",
          schema = @Schema(minLength = 1, maxLength = 128, pattern = "^[!-~]+$"))
      @RequestHeader("Idempotency-Key") String idempotencyKey,
      @Valid @RequestBody ReconciliationRangeRequest request) {
    var response = service.create(idempotencyKey, request);
    // A relative URI preserves the caller's gateway prefix without trusting forwarded hosts.
    return ResponseEntity.status(HttpStatus.ACCEPTED)
        .location(URI.create("ranges/" + response.executionId()))
        .body(response);
  }

  @Operation(operationId = "getReconciliationRange", summary = "Read reconciliation range progress")
  @ApiResponse(responseCode = "200", description = "Current range progress")
  @ApiResponse(responseCode = "400", description = "Invalid executionId",
      content = @Content(schema = @Schema(implementation = ProblemJson.class)))
  @ApiResponse(responseCode = "404", description = "Range execution not found in this environment",
      content = @Content(schema = @Schema(implementation = ProblemJson.class)))
  @GetMapping(value = BASE_PATH + "/{executionId}", produces = MediaType.APPLICATION_JSON_VALUE)
  public ReconciliationRangeResponse get(
      @Parameter(schema = @Schema(type = "string", format = "uuid"))
      @PathVariable String executionId) {
    return service.get(executionId);
  }
}
