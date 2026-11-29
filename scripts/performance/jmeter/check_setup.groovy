import groovy.json.JsonSlurper

try {
    if (prev.getResponseCode() != '200') throw new IllegalStateException('setup_http_error')
    def value = new JsonSlurper().parseText(prev.getResponseDataAsString())
    def csrf = (prev.getResponseHeaders() =~ /(?im)^set-cookie:\s*csrf-token=([^;\r\n]+)/)
    if (csrf.find()) props.setProperty('javaqa.csrf', csrf.group(1))
    def session = (prev.getResponseHeaders() =~ /(?im)^set-cookie:\s*JAVAQA_SESSION=([^;\r\n]+)/)
    if (session.find()) props.setProperty('javaqa.session', session.group(1))
    if (Parameters == 'session') {
        if (!props.getProperty('javaqa.csrf')) throw new IllegalStateException('missing_csrf_cookie')
        if (props.getProperty('auth_mode') == 'cookies' && !value.user) throw new IllegalStateException('session_not_authenticated')
    } else if (Parameters == 'login') {
        if (!value.success || !value.user || !props.getProperty('javaqa.session')) throw new IllegalStateException('development_login_failed')
    } else if (Parameters == 'chat') {
        if (!(value.id instanceof String)) throw new IllegalStateException('setup_chat_failed')
        props.setProperty('javaqa.chat', value.id)
    }
} catch (Exception ignored) {
    prev.setSuccessful(false)
    prev.setResponseMessage('Setup/authentication contract failed; inspect local configuration without exporting credentials')
}
