import groovy.json.JsonSlurper
def body=prev.getResponseDataAsString()
def frames=[];def errors=[];boolean done=false
try {
 body.eachLine{line ->
  if(line.startsWith('data:')) {
   def value=line.substring(5).trim()
   if(value=='[DONE]') done=true
   else if(value) frames.add(new JsonSlurper().parseText(value))
  }
 }
} catch(Exception ignored){ errors.add('invalid_sse') }
def answer=frames.findAll{it.type=='text-delta'}.collect{it.delta ?: ''}.join('')
def citations=frames.findAll{it.type=='tool-output-available'}.collectMany{it.output instanceof List ? it.output : []}
errors.addAll(frames.findAll{it.type=='error'}.collect{it.errorText ?: 'error_frame'})
def statuses=frames.findAll{it.type=='data-answer-status'}.collect{it.data?.status}
def proof=frames.find{it.type=='data-evidence-provenance'}?.data
boolean relaxed=props.getProperty('relaxed_generation','false')=='true'
boolean ok=prev.getResponseCode()=='200' && done && frames.any{it.type=='finish'} && errors.isEmpty() && statuses.isEmpty() && answer.trim() && (relaxed || !citations.isEmpty()) && proof?.complete==true
vars.put('real_outcome',ok ? 'success' : 'business_or_transport_failure')
vars.put('answer_chars',answer.length().toString());vars.put('citation_count',citations.size().toString())
vars.put('business_error',(errors+statuses).join('|').take(200))
prev.setSuccessful(ok)
if(!ok) prev.setResponseMessage('real_chat_failed: '+vars.get('business_error'))
// Actual responses contain evidence excerpts: retain only in the private runtime, never the evidence archive.
new File(props.getProperty('private_answers'),vars.get('response_id')+'.json').setText(body,'UTF-8')
