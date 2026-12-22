package it.gov.pagopa.gpd.technicalsupport.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import it.gov.pagopa.gpd.technicalsupport.exception.AppException;
import it.gov.pagopa.gpd.technicalsupport.model.reconciliation.ReconciliationRangeResponse;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(ReconciliationRangeController.class)
class ReconciliationRangeControllerTest {
  private static final String PATH = "/internal/position-status-reconciliation/ranges";
  private static final String ID = "80be54f9-c6e1-4c47-8e8d-9323faa6deb4";
  private static final String KEY_HEADER = "Idempotency-Key";
  private static final String KEY = "range-http-test";
  private static final String BODY = """
      {"from":"2026-10-01","to":"2026-10-03","serviceTypes":["GPD","WISP"]}
      """;
  @Autowired private MockMvc mvc;
  @MockitoBean private ReconciliationRangeService service;

  @Test
  void createReturnsAcceptedAndLocationForPolling() throws Exception {
    when(service.create(eq(KEY), any())).thenReturn(response());
    mvc.perform(post(PATH).header(KEY_HEADER, KEY)
            .contentType(MediaType.APPLICATION_JSON).content(BODY))
        .andExpect(status().isAccepted())
        .andExpect(header().string("Location", "ranges/" + ID))
        .andExpect(jsonPath("$.executionId").value(ID))
        .andExpect(jsonPath("$.status").value("CREATED"))
        .andExpect(jsonPath("$.totalDays").value(3))
        .andExpect(jsonPath("$.remainingDays").value(3))
        .andExpect(jsonPath("$.lastError").isEmpty())
        .andExpect(jsonPath("$.ownerId").doesNotExist())
        .andExpect(jsonPath("$.currentDispatch").doesNotExist());
  }

  @Test
  void missingIdempotencyHeaderIsRejectedBeforePersistence() throws Exception {
    mvc.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "{}",
      "{\"from\":\"2026-10-01\",\"to\":\"2026-10-03\",\"serviceTypes\":[]}",
      "{\"from\":\"2026-10-01\",\"to\":\"2026-10-03\",\"serviceTypes\":[null]}",
      "{\"from\":\"bad-date\",\"to\":\"2026-10-03\",\"serviceTypes\":[\"GPD\"]}",
      "{\"from\":\"2026-10-01\",\"to\":\"2026-10-03\",\"serviceTypes\":[\"UNKNOWN\"]}"
  })
  void malformedRequestsNeverReachPersistence(String body) throws Exception {
    mvc.perform(post(PATH).header(KEY_HEADER, KEY)
            .contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest());
    verifyNoInteractions(service);
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 409, 500})
  void creationErrorsKeepTheirHttpStatus(int code) throws Exception {
    when(service.create(eq(KEY), any())).thenThrow(
        new AppException(HttpStatus.valueOf(code), "Request failed", "Failure detail"));
    mvc.perform(post(PATH).header(KEY_HEADER, KEY)
            .contentType(MediaType.APPLICATION_JSON).content(BODY))
        .andExpect(status().is(code))
        .andExpect(header().doesNotExist("Location"))
        .andExpect(jsonPath("$.detail").value("Failure detail"));
  }

  @Test
  void getReturnsCurrentProgress() throws Exception {
    when(service.get(ID)).thenReturn(response());
    mvc.perform(get(PATH + "/" + ID))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.executionId").value(ID))
        .andExpect(jsonPath("$.completedDays").value(0))
        .andExpect(jsonPath("$.serviceTypes[1]").value("WISP"));
  }

  @ParameterizedTest
  @ValueSource(ints = {400, 404})
  void getErrorsKeepTheirHttpStatus(int code) throws Exception {
    when(service.get(ID)).thenThrow(
        new AppException(HttpStatus.valueOf(code), "Read failed", "Failure detail"));
    mvc.perform(get(PATH + "/" + ID)).andExpect(status().is(code));
  }

  private ReconciliationRangeResponse response() {
    return new ReconciliationRangeResponse(ID, "dev", "2026-10-01", "2026-10-03",
        List.of("GPD", "WISP"), "CREATED", "2026-10-01", 3, 0, 3,
        "2026-12-11T12:00:00Z", "2026-12-11T12:00:00Z", null, Map.of());
  }
}
