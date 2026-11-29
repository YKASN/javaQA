package com.javaqa.backend;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.*;

/** Explicit operator reconciliation of verified upstream usage; never a grant or anonymous refund. */
@RestController
class ModelQuotaMaintenanceController {
    private final ModelGuardSettings settings;private final ModelQuotaLedger ledger;
    ModelQuotaMaintenanceController(ModelGuardSettings settings,ModelQuotaLedger ledger){this.settings=settings;this.ledger=ledger;}
    @PostMapping("/internal/python/model-quota/reconcile")
    Object reconcile(@RequestHeader(value="X-Model-Quota-Maintenance-Token",required=false) String secret,@RequestBody JsonNode body){
        if(settings.maintenanceToken.length()<32 || secret==null || !Json.equal(settings.maintenanceToken,secret))throw new ApiException(403,"quota_maintenance_authentication_required");
        String attempt=Json.required(body,"attempt_id",100),fp=Json.required(body,"expected_fingerprint",64);
        if(!fp.matches("[a-f0-9]{64}") || !"verified_provider_usage".equals(body.path("reason").asText())
            || !body.path("actual_tokens").isIntegralNumber() || !body.path("actual_tokens").canConvertToLong())throw new ApiException(422,"invalid_quota_reconciliation");
        return ledger.reconcile(attempt,body.path("actual_tokens").asLong(),fp);
    }
}
