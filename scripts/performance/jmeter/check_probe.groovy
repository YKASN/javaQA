import groovy.json.JsonSlurper

def outcome = 'contract_error'
try {
    if (prev.getResponseCode() != '200') {
        outcome = prev.getResponseCode() == '429' ? 'overload_rejected' : prev.getResponseCode() == '503' ? 'dependency_unavailable' : 'http_error'
        // Export only a bounded machine code, never arbitrary response text/credentials.
        try {
            def failure = new JsonSlurper().parseText(prev.getResponseDataAsString())
            def code = failure.message ?: failure.detail
            if (code instanceof String && code ==~ /[a-z][a-z0-9_]{0,79}/) vars.put('perf_error_code', code)
        } catch (Exception ignored) {}
        throw new IllegalStateException()
    }
    def value = new JsonSlurper().parseText(prev.getResponseDataAsString())
    if (value.access_policy != props.getProperty('access_policy')) throw new IllegalStateException()
    if (value.simulated != true || value.persisted != false || value.profile != 'performance-only' || value.weight_mode != 'fast') throw new IllegalStateException()
    if (value.status == 'no_context') { outcome = 'no_context'; throw new IllegalStateException() }
    if (value.status != 'success' || !(value.top_k_count instanceof Number) || value.top_k_count < 1 ||
        !(value.top_k_sha256 ==~ /[a-f0-9]{64}/) || !(value.request_id instanceof String)) throw new IllegalStateException()
    if (props.getProperty('identity_mode') == 'independent' && vars.get('enterprise_expected_top_k_sha256') && value.top_k_sha256 != vars.get('enterprise_expected_top_k_sha256')) {
        outcome = 'employee_evidence_mismatch'; throw new IllegalStateException()
    }
    def timingContract = value.timing_contract ?: 'python-orchestration-v1'
    if (!(timingContract in ['java-business-v2','python-orchestration-v1'])) throw new IllegalStateException()
    vars.put('perf_timing_contract', timingContract)
    def computeField = timingContract == 'java-business-v2' ? 'python_compute_ms' : 'agent_total_ms'
    (['retrieval_with_access_ms','generation_roundtrip_ms','release_access_ms','java_python_rpc_ms','java_controller_ms'] + [computeField]).each { field ->
        def number = value.timings[field]
        if (!(number instanceof Number) || !Double.isFinite(number.doubleValue()) || number < 0) throw new IllegalStateException()
        vars.put('perf_' + field, number.toString())
    }
    ['java_admission_wait_ms','java_remote_call_ms'].each { field ->
        def number = value.timings[field]
        if (!(number instanceof Number) || !Double.isFinite(number.doubleValue()) || number < 0) throw new IllegalStateException()
        vars.put('perf_' + field, number.toString())
    }
    ['delay_actual_ms','delay_target_ms'].each { field ->
        def number = value[field]
        if (!(number instanceof Number) || !Double.isFinite(number.doubleValue()) || number < 0) throw new IllegalStateException()
        vars.put('perf_' + field, number.toString())
    }
    def preparation = props.getProperty('preparation_only', 'false') == 'true'
    if (preparation) {
        if (value.test_boundary != 'generation_payload_ready' || value.generation_called != false ||
            !(value.payload_bytes instanceof Number) || value.payload_bytes < 1 ||
            !(value.payload_sha256 ==~ /[a-f0-9]{64}/) || value.delay_actual_ms != 0 || value.delay_target_ms != 0) throw new IllegalStateException()
    } else if (value.test_boundary == 'generation_payload_ready') throw new IllegalStateException()
    vars.put('perf_request_id', value.request_id)
    vars.put('perf_top_k_count', value.top_k_count.toString())
    vars.put('perf_top_k_sha256', value.top_k_sha256)
    vars.put('perf_non_simulated_ms', (prev.getTime() - value.delay_actual_ms).toString())
    if (value.observation != null) {
        if (value.observation.version != 1 || value.observation.dropped_spans != 0) throw new IllegalStateException()
        value.observation.java_timings = value.timings.findAll { key, number -> key.startsWith('java_') }
        vars.put('perf_observation_b64', groovy.json.JsonOutput.toJson(value.observation).getBytes('UTF-8').encodeBase64().toString())
    }
    outcome = 'success' 
} catch (Exception ignored) {
    prev.setSuccessful(false)
    prev.setResponseMessage('Performance probe failed: ' + outcome)
}
vars.put('perf_outcome', outcome)
