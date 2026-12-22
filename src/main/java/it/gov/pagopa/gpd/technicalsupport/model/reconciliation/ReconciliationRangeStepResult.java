package it.gov.pagopa.gpd.technicalsupport.model.reconciliation;

public record ReconciliationRangeStepResult(
    ReconciliationRangeSnapshot snapshot, ReconciliationRangeAction action) {}
