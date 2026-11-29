import groovy.json.JsonSlurper
def outcome = 'contract_error'
try {
    if (prev.getResponseCode() != '200') { outcome = 'http_error'; throw new IllegalStateException() }
    def value = new JsonSlurper().parseText(prev.getResponseDataAsString())
    if (value.profile != 'java-chat-context-v2' || value.weight_mode != 'fast' || value.persisted != false || value.generation_called != false ||
        !(value.context_sha256 ==~ /[a-f0-9]{64}/) || !(value.context_count instanceof Number) || value.context_count < 0 ||
        !(value.context_load_ms instanceof Number) || value.context_load_ms < 0) throw new IllegalStateException()
    def expected = vars.get('enterprise_expected_context_sha256')
    if (expected && expected != value.context_sha256) throw new IllegalStateException()
    vars.put('perf_context_load_ms', value.context_load_ms.toString())
    if (value.diagnostics_ms instanceof Map) vars.put('perf_observation_b64', groovy.json.JsonOutput.toJson([trace_id:value.diagnostics_id, timings_ms:value.diagnostics_ms, jvm:value.diagnostics_jvm]).getBytes('UTF-8').encodeBase64().toString())
    outcome = 'success'
} catch (Exception ignored) {
    prev.setSuccessful(false)
    prev.setResponseMessage('Authorized context assembly contract failed')
}
vars.put('perf_outcome', outcome)
