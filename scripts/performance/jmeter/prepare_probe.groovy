import groovy.json.JsonOutput
import org.apache.jmeter.protocol.http.control.Header
import org.apache.jmeter.protocol.http.control.HeaderManager

props.getProperty('sample_variables').split(',').each { vars.put(it, '') }
def identity = null
if (props.getProperty('identity_mode') == 'independent') {
    synchronized (props) {
        if (props.get('enterprise.identities') == null) {
            // Materialize lazy JSON maps before publishing them to sampler threads.
            def parsed = new groovy.json.JsonSlurper().parse(new File(props.getProperty('identities_file')), 'UTF-8')
            props.put('enterprise.identities', Collections.unmodifiableList(parsed.collect { Collections.unmodifiableMap(new HashMap(it)) }))
            props.put('enterprise.next', new java.util.concurrent.atomic.AtomicLong(0))
        }
    }
    def people = props.get('enterprise.identities')
    long sequence = props.get('enterprise.next').getAndIncrement()
    def slot = props.getProperty('model') == 'closed' ? ctx.getThreadNum() : props.getProperty('employee_pattern','balanced') == 'hotspot' ? (sequence % 2 == 0 ? 0 : (int)(1 + Math.floorDiv(sequence,2L) % (people.size()-1))) : (int)(sequence % people.size())
    identity = people[slot]
    vars.put('perf_employee_slot', slot.toString())
    vars.put('enterprise_chat', identity.chat_id)
    vars.put('enterprise_expected_top_k_sha256', identity.expected_top_k_sha256 ?: '')
    vars.put('enterprise_expected_context_sha256', identity.expected_context_sha256 ?: '')
}
def query = vars.get('query') ?: new String(props.getProperty('warmup_query_b64').decodeBase64(), 'UTF-8')
vars.put('probe_json', JsonOutput.toJson([chat_id:identity?.chat_id ?: props.getProperty('javaqa.chat'), query:query, top_k:Integer.parseInt(props.getProperty('top_k')), weight_mode:props.getProperty('weight_mode','fast')]))
def headers = new HeaderManager()
headers.add(new Header('Content-Type', 'application/json'))
headers.add(new Header('x-csrf-token', identity?.csrf ?: props.getProperty('javaqa.csrf')))
headers.add(new Header('Cookie', 'JAVAQA_SESSION=' + (identity?.session ?: props.getProperty('javaqa.session')) + '; csrf-token=' + (identity?.csrf ?: props.getProperty('javaqa.csrf'))))
sampler.setHeaderManager(headers)
