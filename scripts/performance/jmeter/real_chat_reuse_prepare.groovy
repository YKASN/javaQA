import groovy.json.JsonSlurper
import groovy.json.JsonOutput
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

long entered=System.currentTimeMillis()
vars.put('arrival_epoch_ms',entered.toString())
def people=new JsonSlurper().parse(new File(props.getProperty('identities_file')),'UTF-8')
def person=people[ctx.getThreadNum()]
def queries=new File(props.getProperty('queries_file')).readLines('UTF-8').findAll{it.trim()}
int round=vars.getIteration()-1
def query=queries[(round+ctx.getThreadNum())%queries.size()]
vars.put('employee_id',person.user_id)
vars.put('real_cookie',"JAVAQA_SESSION=${person.session}; csrf-token=${person.csrf}")
vars.put('real_csrf',person.csrf)
vars.put('real_outcome','setup_failed');vars.put('answer_chars','0');vars.put('citation_count','0');vars.put('business_error','')
def client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).version(HttpClient.Version.HTTP_1_1).build()
def base=props.getProperty('base_url')
def id=vars.get('session_cache_chat')
def message
if(!id){
    def created=client.send(HttpRequest.newBuilder(URI.create(base+'/api/chats')).timeout(Duration.ofSeconds(15))
        .header('Cookie',vars.get('real_cookie')).header('x-csrf-token',person.csrf).header('Content-Type','application/json')
        .POST(HttpRequest.BodyPublishers.ofString(JsonOutput.toJson([input:query,weight_mode:'fast']))).build(),HttpResponse.BodyHandlers.ofString())
    if(created.statusCode()!=200)throw new IllegalStateException('persistent_chat_create_'+created.statusCode())
    id=new JsonSlurper().parseText(created.body()).id
    vars.put('session_cache_chat',id)
    def detail=client.send(HttpRequest.newBuilder(URI.create(base+'/api/chats/'+id)).timeout(Duration.ofSeconds(15))
        .header('Cookie',vars.get('real_cookie')).GET().build(),HttpResponse.BodyHandlers.ofString())
    if(detail.statusCode()!=200)throw new IllegalStateException('persistent_chat_detail_'+detail.statusCode())
    message=new JsonSlurper().parseText(detail.body()).messages.find{it.role=='user'}
    if(!message)throw new IllegalStateException('persistent_chat_initial_user_missing')
}else{
    message=[id:UUID.randomUUID().toString(),role:'user',parts:[[type:'text',text:query]]]
}
vars.put('chat_path','/api/chats/'+id)
vars.put('chat_json',JsonOutput.toJson([messages:[message]]))
vars.put('response_id',UUID.randomUUID().toString())
vars.put('real_outcome','pending')
vars.put('setup_ms',(System.currentTimeMillis()-entered).toString())
