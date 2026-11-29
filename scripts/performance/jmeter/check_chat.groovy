import groovy.json.JsonSlurper
def outcome = 'contract_error'
try {
    if (prev.getResponseCode() != '200') { outcome = 'http_error'; throw new IllegalStateException() }
    def value = new JsonSlurper().parseText(prev.getResponseDataAsString())
    if (value.id != vars.get('enterprise_chat') || value.isOwner != true || value.visibility != 'private' || !(value.messages instanceof List)) throw new IllegalStateException()
    outcome = 'success'
} catch (Exception ignored) {
    prev.setSuccessful(false)
    prev.setResponseMessage('Owned chat read contract failed')
}
vars.put('perf_outcome', outcome)
