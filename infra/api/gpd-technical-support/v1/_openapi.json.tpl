{
  "openapi" : "3.0.1",
  "info" : {
    "description" : "Technical support APIs for GPD",
    "termsOfService" : "https://www.pagopa.gov.it/",
    "title" : "GPD Technical Support",
    "version" : "0.0.9-6-PIDM-2546-reconciliation-range"
  },
  "servers" : [ {
    "url" : "https://${host}/gpd-technical-support"
  } ],
  "paths" : {
    "/internal/position-status-reconciliation" : {
      "parameters" : [ {
        "description" : "This header identifies the call, if not passed it is self-generated. This ID is returned in the response.",
        "in" : "header",
        "name" : "X-Request-Id",
        "schema" : {
          "type" : "string"
        }
      } ],
      "post" : {
        "description" : "Starts an asynchronous reconciliation process for the requested date interval and service types.",
        "operationId" : "start",
        "requestBody" : {
          "content" : {
            "application/json" : {
              "schema" : {
                "$ref" : "#/components/schemas/PositionStatusReconciliationRequest"
              }
            }
          },
          "required" : true
        },
        "responses" : {
          "202" : {
            "content" : {
              "application/json" : {
                "schema" : {
                  "$ref" : "#/components/schemas/PositionStatusReconciliationResponse"
                }
              }
            },
            "description" : "Reconciliation request accepted",
            "headers" : {
              "X-Request-Id" : {
                "description" : "This header identifies the call",
                "schema" : {
                  "type" : "string"
                }
              }
            }
          },
          "400" : {
            "content" : {
              "application/json" : {
                "schema" : {
                  "$ref" : "#/components/schemas/PositionStatusReconciliationResponse"
                }
              }
            },
            "description" : "Invalid reconciliation request",
            "headers" : {
              "X-Request-Id" : {
                "description" : "This header identifies the call",
                "schema" : {
                  "type" : "string"
                }
              }
            }
          },
          "401" : {
            "content" : {
              "application/json" : {
                "schema" : {
                  "$ref" : "#/components/schemas/PositionStatusReconciliationResponse"
                }
              }
            },
            "description" : "Unauthorized",
            "headers" : {
              "X-Request-Id" : {
                "description" : "This header identifies the call",
                "schema" : {
                  "type" : "string"
                }
              }
            }
          },
          "500" : {
            "content" : {
              "application/json" : {
                "schema" : {
                  "$ref" : "#/components/schemas/PositionStatusReconciliationResponse"
                }
              }
            },
            "description" : "Internal server error",
            "headers" : {
              "X-Request-Id" : {
                "description" : "This header identifies the call",
                "schema" : {
                  "type" : "string"
                }
              }
            }
          }
        },
        "summary" : "Start payment position status reconciliation",
        "tags" : [ "position-status-reconciliation-controller" ]
      }
    },
    "/internal/position-status-reconciliation/ranges" : {
      "parameters" : [ {
        "description" : "This header identifies the call, if not passed it is self-generated. This ID is returned in the response.",
        "in" : "header",
        "name" : "X-Request-Id",
        "schema" : {
          "type" : "string"
        }
      } ],
      "post" : {
        "description" : "Persists the range for discovery by the persistent worker. Repeat the same Idempotency-Key and parameters to retrieve its current state without restarting it. Reusing the key with different parameters returns 409. Daily submissions use force=false.",
        "operationId" : "createReconciliationRange",
        "parameters" : [ {
          "description" : "Stable key for one range; reuse for retries",
          "in" : "header",
          "name" : "Idempotency-Key",
          "required" : true,
          "schema" : {
            "maxLength" : 128,
            "minLength" : 1,
            "pattern" : "^[!-~]+$",
            "type" : "string"
          }
        } ],
        "requestBody" : {
          "content" : {
            "application/json" : {
              "schema" : {
                "$ref" : "#/components/schemas/ReconciliationRangeRequest"
              }
            }
          },
          "required" : true
        },
        "responses" : {
          "202" : {
            "content" : {
              "application/json" : {
                "schema" : {
                  "$ref" : "#/components/schemas/ReconciliationRangeResponse"
                }
              }
            },
            "description" : "Range persisted or existing range returned",
            "headers" : {
              "Location" : {
                "description" : "Relative URI resolved against the POST request URI",
                "schema" : {
                  "type" : "string",
                  "format" : "uri-reference"
                },
                "style" : "simple"
              },
              "X-Request-Id" : {
                "description" : "This header identifies the call",
                "schema" : {
                  "type" : "string"
                }
              }
            }
          },
          "400" : {
            "content" : {
              "application/json" : {
                "schema" : {
                  "$ref" : "#/components/schemas/ProblemJson"
                }
              }
            },
            "description" : "Invalid request or Idempotency-Key",
            "headers" : {
              "X-Request-Id" : {
                "description" : "This header identifies the call",
                "schema" : {
                  "type" : "string"
                }
              }
            }
          },
          "409" : {
            "content" : {
              "application/json" : {
                "schema" : {
                  "$ref" : "#/components/schemas/ProblemJson"
                }
              }
            },
            "description" : "Idempotency-Key already used with different parameters",
            "headers" : {
              "X-Request-Id" : {
                "description" : "This header identifies the call",
                "schema" : {
                  "type" : "string"
                }
              }
            }
          }
        },
        "summary" : "Create or retrieve a reconciliation range",
        "tags" : [ "reconciliation-range-controller" ]
      }
    },
    "/internal/position-status-reconciliation/ranges/{executionId}" : {
      "get" : {
        "operationId" : "getReconciliationRange",
        "parameters" : [ {
          "in" : "path",
          "name" : "executionId",
          "required" : true,
          "schema" : {
            "type" : "string",
            "format" : "uuid"
          }
        } ],
        "responses" : {
          "200" : {
            "content" : {
              "application/json" : {
                "schema" : {
                  "$ref" : "#/components/schemas/ReconciliationRangeResponse"
                }
              }
            },
            "description" : "Current range progress",
            "headers" : {
              "X-Request-Id" : {
                "description" : "This header identifies the call",
                "schema" : {
                  "type" : "string"
                }
              }
            }
          },
          "400" : {
            "content" : {
              "application/json" : {
                "schema" : {
                  "$ref" : "#/components/schemas/ProblemJson"
                }
              }
            },
            "description" : "Invalid executionId",
            "headers" : {
              "X-Request-Id" : {
                "description" : "This header identifies the call",
                "schema" : {
                  "type" : "string"
                }
              }
            }
          },
          "404" : {
            "content" : {
              "application/json" : {
                "schema" : {
                  "$ref" : "#/components/schemas/ProblemJson"
                }
              }
            },
            "description" : "Range execution not found in this environment",
            "headers" : {
              "X-Request-Id" : {
                "description" : "This header identifies the call",
                "schema" : {
                  "type" : "string"
                }
              }
            }
          }
        },
        "summary" : "Read reconciliation range progress",
        "tags" : [ "reconciliation-range-controller" ]
      },
      "parameters" : [ {
        "description" : "This header identifies the call, if not passed it is self-generated. This ID is returned in the response.",
        "in" : "header",
        "name" : "X-Request-Id",
        "schema" : {
          "type" : "string"
        }
      } ]
    }
  },
  "components" : {
    "schemas" : {
      "PositionStatusReconciliationRequest" : {
        "required" : [ "from", "serviceTypes", "to" ],
        "type" : "object",
        "properties" : {
          "force" : {
            "type" : "boolean"
          },
          "from" : {
            "type" : "string",
            "format" : "date"
          },
          "serviceTypes" : {
            "minItems" : 1,
            "type" : "array",
            "items" : {
              "type" : "string",
              "enum" : [ "ACA", "GPD", "WISP" ]
            }
          },
          "to" : {
            "type" : "string",
            "format" : "date"
          }
        }
      },
      "PositionStatusReconciliationResponse" : {
        "type" : "object",
        "properties" : {
          "accepted" : {
            "type" : "boolean"
          },
          "runs" : {
            "type" : "array",
            "items" : {
              "$ref" : "#/components/schemas/ReconciliationRunResponse"
            }
          }
        }
      },
      "ProblemJson" : {
        "type" : "object",
        "properties" : {
          "detail" : {
            "type" : "string",
            "description" : "A human readable explanation specific to this occurrence of the problem.",
            "example" : "There was an error processing the request"
          },
          "status" : {
            "maximum" : 600,
            "minimum" : 100,
            "type" : "integer",
            "description" : "The HTTP status code generated by the origin server for this occurrence of the problem.",
            "format" : "int32",
            "example" : 200
          },
          "title" : {
            "type" : "string",
            "description" : "A short, summary of the problem type. Written in english and readable for engineers (usually not suited for non technical stakeholders and not localized); example: Service Unavailable"
          }
        }
      },
      "ReconciliationRangeRequest" : {
        "required" : [ "from", "serviceTypes", "to" ],
        "type" : "object",
        "properties" : {
          "from" : {
            "type" : "string",
            "format" : "date"
          },
          "serviceTypes" : {
            "minItems" : 1,
            "type" : "array",
            "items" : {
              "type" : "string",
              "enum" : [ "ACA", "GPD", "WISP" ]
            }
          },
          "to" : {
            "type" : "string",
            "format" : "date"
          }
        }
      },
      "ReconciliationRangeResponse" : {
        "type" : "object",
        "properties" : {
          "completedAt" : {
            "type" : "string",
            "format" : "date-time",
            "nullable" : true
          },
          "completedDays" : {
            "type" : "integer",
            "format" : "int32"
          },
          "createdAt" : {
            "type" : "string",
            "format" : "date-time"
          },
          "currentDay" : {
            "type" : "string",
            "format" : "date",
            "nullable" : true
          },
          "environment" : {
            "type" : "string",
            "enum" : [ "dev", "uat", "prod" ]
          },
          "executionId" : {
            "type" : "string",
            "format" : "uuid"
          },
          "from" : {
            "type" : "string",
            "format" : "date"
          },
          "lastError" : {
            "type" : "object",
            "additionalProperties" : {
              "type" : "object"
            }
          },
          "remainingDays" : {
            "type" : "integer",
            "format" : "int32"
          },
          "serviceTypes" : {
            "type" : "array",
            "items" : {
              "type" : "string",
              "enum" : [ "ACA", "GPD", "WISP" ]
            }
          },
          "status" : {
            "type" : "string",
            "enum" : [ "CREATED", "RUNNING", "COMPLETED", "FAILED", "BLOCKED", "PAUSED" ]
          },
          "to" : {
            "type" : "string",
            "format" : "date"
          },
          "totalDays" : {
            "type" : "integer",
            "format" : "int32"
          },
          "updatedAt" : {
            "type" : "string",
            "format" : "date-time"
          }
        }
      },
      "ReconciliationRunResponse" : {
        "type" : "object",
        "properties" : {
          "day" : {
            "type" : "string",
            "format" : "date"
          },
          "executionId" : {
            "type" : "string"
          },
          "logicalRunKey" : {
            "type" : "string"
          },
          "serviceTypes" : {
            "type" : "array",
            "items" : {
              "type" : "string",
              "enum" : [ "ACA", "GPD", "WISP" ]
            }
          },
          "status" : {
            "type" : "string",
            "enum" : [ "CREATED", "RUNNING", "DONE", "FAILED", "SKIPPED" ]
          }
        }
      }
    },
    "securitySchemes" : {
      "ApiKey" : {
        "description" : "API key required to access the service.",
        "in" : "header",
        "name" : "Ocp-Apim-Subscription-Key",
        "type" : "apiKey"
      }
    }
  }
}
