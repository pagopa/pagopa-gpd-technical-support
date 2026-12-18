package it.gov.pagopa.gpd.technicalsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import it.gov.pagopa.gpd.technicalsupport.config.OpenApiConfig;
import it.gov.pagopa.gpd.technicalsupport.controller.PositionStatusReconciliationController;
import it.gov.pagopa.gpd.technicalsupport.controller.ReconciliationRangeController;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.PositionStatusReconciliationOrchestrator;
import it.gov.pagopa.gpd.technicalsupport.service.reconciliation.ReconciliationRangeService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@WebMvcTest(
    controllers = {
      PositionStatusReconciliationController.class,
      ReconciliationRangeController.class
    },
    properties = {
      "springdoc.api-docs.enabled=true",
      "springdoc.enable-default-api-docs=true"
    })
@Import(OpenApiConfig.class)
@EnableConfigurationProperties(SpringDocConfigProperties.class)
@ImportAutoConfiguration({
  SpringDocConfiguration.class,
  SpringDocWebMvcConfiguration.class
})
class OpenApiGenerationTest {
  private static final String DAILY_PATH = "/internal/position-status-reconciliation";
  private static final String RANGE_PATH = DAILY_PATH + "/ranges";
  private static final String APIM_SERVER = "https://${host}/gpd-technical-support";
  private static final String SCHEMAS_POINTER = "/components/schemas/ReconciliationRangeResponse/properties/";

  @Autowired private MockMvc mockMvc;
  @Autowired private JsonMapper objectMapper;
  @MockitoBean private PositionStatusReconciliationOrchestrator orchestrator;
  @MockitoBean private ReconciliationRangeService rangeService;

  @Test
  void swaggerSpringPlugin() throws Exception {
    String openApiJson = mockMvc.perform(get("/v3/api-docs"))
        .andExpect(status().isOk())
        .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

    ObjectNode document = (ObjectNode) objectMapper.readTree(openApiJson);
    assertThat(document.path("openapi").asString()).startsWith("3.0.");
    assertThat(document.path("paths").path(DAILY_PATH).has("post")).isTrue();
    assertThat(document.path("paths").path(RANGE_PATH).has("post")).isTrue();
    assertThat(document.path("paths").path(RANGE_PATH + "/{executionId}").has("get")).isTrue();
    assertNullableString(document.at(SCHEMAS_POINTER + "currentDay"), "date");
    assertNullableString(document.at(SCHEMAS_POINTER + "completedAt"), "date-time");
    assertNoUnionTypes(document);

    // Both files come from the same API model; only the APIM server is parameterized.
    ObjectNode apimDocument = document.deepCopy();
    apimDocument.putArray("servers").addObject().put("url", APIM_SERVER);
    assertThat(apimDocument.path("servers").get(0).path("url").asString()).isEqualTo(APIM_SERVER);

    writeDocument(Path.of("openapi", "openapi.json"), document);
    writeDocument(Path.of("infra", "api", "gpd-technical-support", "v1", "_openapi.json.tpl"),
        apimDocument);
  }

  private void assertNullableString(JsonNode schema, String format) {
    assertThat(schema.path("type").asString()).isEqualTo("string");
    assertThat(schema.path("nullable").asBoolean()).isTrue();
    assertThat(schema.path("format").asString()).isEqualTo(format);
  }

  private void assertNoUnionTypes(JsonNode node) {
    if (node.isObject()) {
      assertThat(node.path("type").isArray()).as("OpenAPI 3.0 requires a single schema type").isFalse();
      assertThat(node.path("type").asString()).isNotEqualTo("null");
    }
    if (node.isArray() || node.isObject()) {
      node.forEach(this::assertNoUnionTypes);
    }
  }

  private void writeDocument(Path destination, JsonNode document) throws IOException {
    Files.createDirectories(destination.getParent());
    String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(document);
    Files.writeString(destination, json + "\n", StandardCharsets.UTF_8);
  }
}
