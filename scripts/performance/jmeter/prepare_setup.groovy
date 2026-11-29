import org.apache.jmeter.protocol.http.control.Header
import org.apache.jmeter.protocol.http.control.HeaderManager

def headers = new HeaderManager()
headers.add(new Header('Content-Type', 'application/json'))
headers.add(new Header('x-csrf-token', props.getProperty('javaqa.csrf', '')))
if (props.getProperty('auth_mode') == 'cookies' || sampler.getMethod() == 'DELETE') {
    headers.add(new Header('Cookie', 'JAVAQA_SESSION=' + props.getProperty('javaqa.session', '') + '; csrf-token=' + props.getProperty('javaqa.csrf', '')))
}
sampler.setHeaderManager(headers)
