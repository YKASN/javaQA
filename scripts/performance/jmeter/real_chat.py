"""JMeter real local-model Fast chat; full completion, not token-stream capacity."""
import argparse
import csv
import hashlib
import json
import math
from pathlib import Path
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from urllib.parse import urlsplit

from build_plan import element, prop, loop, jsr
from install import ROOT, HOME


def classify(body,relaxed=False):
    """Offline contract oracle used by the tooling regressions."""
    frames=[];done=False
    try:
        for line in body.splitlines():
            if not line.startswith('data:'):continue
            value=line[5:].strip()
            if value=='[DONE]':done=True
            elif value:frames.append(json.loads(value))
    except ValueError:return False
    return (done and any(x.get('type')=='finish' for x in frames)
        and not any(x.get('type') in ('error','data-answer-status') for x in frames)
        and any(x.get('type')=='text-delta' and x.get('delta','').strip() for x in frames)
        and (relaxed or any(x.get('type')=='tool-output-available' and isinstance(x.get('output'),list) and x['output'] for x in frames))
        and any(x.get('type')=='data-evidence-provenance' and x.get('data',{}).get('complete') is True for x in frames))


def plan(args,path):
    doc=ET.Element('jmeterTestPlan',version='1.2',properties='5.0',jmeter='5.6.3');root=ET.SubElement(doc,'hashTree')
    test,tree=element(root,'TestPlan','TestPlanGui','Real local Llama Fast complete answers')
    prop(test,'TestPlan.functional_mode','false','boolProp')
    udv=ET.SubElement(test,'elementProp',name='TestPlan.user_defined_variables',elementType='Arguments');ET.SubElement(udv,'collectionProp',name='Arguments.arguments')
    clock,clock_tree=element(tree,'SetupThreadGroup','SetupThreadGroupGui','Load origin only')
    prop(clock,'ThreadGroup.num_threads','1');prop(clock,'ThreadGroup.ramp_time','0');loop(clock,'1')
    sampler,_=element(clock_tree,'JSR223Sampler','TestBeanGUI','load/clock')
    prop(sampler,'scriptLanguage','groovy');prop(sampler,'script',"props.put('real_load_origin',System.currentTimeMillis().toString()); SampleResult.setSuccessful(true)")
    if args.model=='closed':
        group,children=element(tree,'ThreadGroup','ThreadGroupGui','Closed real chats')
        prop(group,'ThreadGroup.num_threads',str(args.users));prop(group,'ThreadGroup.ramp_time','0');loop(group,str(args.loops))
    else:
        kind='org.apache.jmeter.threads.openmodel.OpenModelThreadGroup'
        group,children=element(tree,kind,'org.apache.jmeter.threads.openmodel.gui.OpenModelThreadGroupGui','Real chat open arrivals')
        from enterprise import schedule
        prop(group,'OpenModelThreadGroup.schedule',schedule(args.stages,args.drain_seconds))
        prop(group,'OpenModelThreadGroup.random_seed','42')
    prop(group,'ThreadGroup.on_sample_error','continue')
    node,checks=element(children,'HTTPSamplerProxy','HttpTestSampleGui','real-chat')
    arguments=ET.SubElement(node,'elementProp',name='HTTPsampler.Arguments',elementType='Arguments');collection=ET.SubElement(arguments,'collectionProp',name='Arguments.arguments')
    argument=ET.SubElement(collection,'elementProp',name='',elementType='HTTPArgument')
    prop(argument,'HTTPArgument.always_encode','false','boolProp');prop(argument,'Argument.value','${chat_json}');prop(argument,'Argument.metadata','=')
    url=urlsplit(args.base_url)
    for k,v in dict(domain=url.hostname,port=str(url.port or 80),protocol='http',path='${chat_path}',method='POST',contentEncoding='UTF-8',connect_timeout='5000',response_timeout=str(args.timeout_seconds*1000)).items():prop(node,'HTTPSampler.'+k,v)
    for k,v in dict(postBodyRaw='true',follow_redirects='false',auto_redirects='false',use_keepalive='true').items():prop(node,'HTTPSampler.'+k,v,'boolProp')
    header,_=element(checks,'HeaderManager','HeaderPanel','Identity and CSRF')
    headers=ET.SubElement(header,'collectionProp',name='HeaderManager.headers')
    for k,v in {'Content-Type':'application/json','Cookie':'${real_cookie}','x-csrf-token':'${real_csrf}'}.items():
        h=ET.SubElement(headers,'elementProp',name=k,elementType='Header');prop(h,'Header.name',k);prop(h,'Header.value',v)
    jsr(checks,'JSR223PreProcessor','real_chat_reuse_prepare.groovy' if getattr(args,'reuse_chats',False) else 'real_chat_prepare.groovy');jsr(checks,'JSR223PostProcessor','real_chat_check.groovy')
    ET.ElementTree(doc).write(path,encoding='utf-8',xml_declaration=True)


def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--track',choices=['real-chat'],required=True)
    p.add_argument('--base-url',required=True);p.add_argument('--identities-file',type=Path,required=True)
    p.add_argument('--queries',type=Path,required=True);p.add_argument('--runtime-config',type=Path,required=True)
    p.add_argument('--output',type=Path,required=True);p.add_argument('--private-answers',type=Path,required=True)
    p.add_argument('--reuse-chats',action='store_true',help='Closed model only: one persistent private chat per JMeter thread');p.add_argument('--users',type=int,default=1);p.add_argument('--loops',type=int,default=1)
    p.add_argument('--model',choices=['closed','arrival','burst'],default='closed');p.add_argument('--rate',type=float,default=.05)
    p.add_argument('--stages-file',type=Path)
    p.add_argument('--duration-seconds',type=int,default=180);p.add_argument('--drain-seconds',type=int,default=240)
    p.add_argument('--timeout-seconds',type=int,default=240);p.add_argument('--jmeter-home',type=Path,default=HOME)
    args=p.parse_args();
    if args.reuse_chats and args.model!='closed':p.error('persistent chat track requires closed per-thread sequencing')
    url=urlsplit(args.base_url)
    if url.hostname not in ('127.0.0.1','localhost') or url.scheme!='http':p.error('loopback only')
    if not 1<=args.users<=10 or not 1<=args.loops<=1000 or not math.isfinite(args.rate) or not 0<args.rate<=2 or not 1<=args.duration_seconds<=3600:p.error('bounded workload required')
    from enterprise import stages_from_file
    args.stages=stages_from_file(args.stages_file) if args.model=='burst' and args.stages_file else [{'name':'steady','rate':args.rate,'seconds':args.duration_seconds}]
    if args.model=='burst' and not args.stages_file:p.error('burst requires explicit stages')
    if any(x['rate']>2 for x in args.stages) or not 0<=args.drain_seconds<=300 or not 1<=args.timeout_seconds<=240:p.error('bounded stages/deadline required')
    config=json.loads(args.runtime_config.read_text())['env']
    if config.get('PERFORMANCE_TEST_ENABLED','false')!='false' or config.get('LLM_MODEL')!='llama3.1:latest' or config.get('LLM_API_BASE')!='http://127.0.0.1:11435/v1':p.error('real local Llama required; no simulator')
    if args.base_url!=config.get('BACKEND_BASE_URL'):p.error('private backend mismatch')
    import requests
    session=requests.Session();session.trust_env=False
    deadline=time.monotonic()+180
    while time.monotonic()<deadline:
        try:
            backend=session.get(args.base_url+'/ready',timeout=2)
            agent=session.get(config['PYTHON_SERVICE_URL']+'/ready',timeout=3)
            if backend.status_code==200 and agent.status_code==200 and agent.json().get('retrieval_ready'):break
        except (requests.RequestException,ValueError):pass
        time.sleep(1)
    else:raise RuntimeError('private_backend_and_retrieval_readiness_required')
    session.close()
    people=json.loads(args.identities_file.read_text());assert len(people)>=args.users
    out=args.output.resolve();out.mkdir(parents=True,exist_ok=False);args.private_answers.mkdir(parents=True,exist_ok=False)
    # Credentials are only copied into the private runtime, never output or the source archive.
    selected=args.private_answers/'identities.json';selected.write_text(json.dumps(people[:args.users]))
    from run import write_properties,source_identity,source_files,percentiles
    before=source_identity();jmx=out/'plan.jmx';plan(args,jmx)
    private_properties=args.private_answers/'jmeter.properties'
    relaxed=config.get('LOCAL_LLM_PERF_RELAXED','false')=='true'
    if relaxed:
        sys.path.insert(0,str(ROOT/'agent'))
        from agent.chat.benchmark_profile import relaxed_local_llm_benchmark
        assert relaxed_local_llm_benchmark(config)
    write_properties(private_properties,dict(relaxed_generation=str(relaxed).lower(),plan_dir=Path(__file__).parent.resolve(),base_url=args.base_url,identities_file=selected,queries_file=args.queries.resolve(),private_answers=args.private_answers.resolve(),
        **{'sample_variables':'employee_id,real_outcome,answer_chars,citation_count,business_error,arrival_epoch_ms,setup_ms','jmeter.save.saveservice.output_format':'csv','jmeter.save.saveservice.print_field_names':'true','jmeter.save.saveservice.autoflush':'true','jmeter.save.saveservice.response_data':'false','jmeter.save.saveservice.response_data.on_error':'false'}))
    manifest={'profile':'real-local-llama-fast-chat-v1','persistent_chat_per_thread':args.reuse_chats,'weight_mode':'fast','generation':'real-local-llama','employees':args.users,'model':args.model,
              'loops':args.loops,'rate':args.rate,'duration_seconds':args.duration_seconds,'drain_seconds':args.drain_seconds,'stages':args.stages,
              'answer_validation':'relaxed-performance-only' if relaxed else 'strict-grounding','source':before,'queries_sha256':hashlib.sha256(args.queries.read_bytes()).hexdigest(),'plan_sha256':hashlib.sha256(jmx.read_bytes()).hexdigest(),
              'identity_session_csrf':'normal Java signed-in identities','chat_creation_timing':'excluded preprocessor; each answer gets a fresh chat',
              'response_timing':'entire normal Chat response; no token-stream metrics','real_answers_persisted':'isolated test database only'}
    (out/'manifest.json').write_text(json.dumps(manifest,indent=2))
    import zipfile
    with zipfile.ZipFile(out/'source.zip','x',zipfile.ZIP_DEFLATED) as z:
        for file in source_files():z.write(file,file.relative_to(ROOT))
    command=['java','-jar',str(args.jmeter_home/'bin/ApacheJMeter.jar'),'-n','-t',str(jmx),'-q',str(private_properties),'-l',str(out/'samples.jtl'),'-j',str(out/'jmeter.log')]
    with (out/'console.log').open('w') as log:r=subprocess.run(command,cwd=ROOT,stdout=log,stderr=subprocess.STDOUT)
    with (out/'samples.jtl').open(encoding='utf-8-sig') as f:all_rows=list(csv.DictReader(f))
    rows=[x for x in all_rows if x['label']=='real-chat']
    successes=[x for x in rows if x['success']=='true' and x.get('real_outcome')=='success'];failures=[x for x in rows if x not in successes]
    seconds=(max(int(x['timeStamp'])+int(x['elapsed']) for x in rows)-min(int(x['timeStamp']) for x in rows))/1000 if rows else 0
    clocks=[x for x in all_rows if x['label']=='load/clock'];origin=(int(clocks[0]['timeStamp'])+int(clocks[0]['elapsed'])) if clocks else min([int(x['timeStamp']) for x in rows],default=0)
    phases=[];offset=0
    for stage in args.stages:
        own=[x for x in rows if offset*1000<=int(x.get('arrival_epoch_ms') or x['timeStamp'])-origin<(offset+stage['seconds'])*1000]
        ok=[x for x in own if x['success']=='true' and x.get('real_outcome')=='success']
        phases.append({**stage,'requests':len(own),'successes':len(ok),'success_e2e_ms':percentiles([int(x['elapsed']) for x in ok])});offset+=stage['seconds']
    events={}
    for row in rows:
        for epoch,key,delta in [(int(row['timeStamp']),'starts',1),(int(row['timeStamp'])+int(row['elapsed']),'completes',1)]:
            second=max(0,(epoch-origin)//1000);event=events.setdefault(second,{'starts':0,'completes':0});event[key]+=delta
    active=0;peak=0;timeline=[]
    for second in range(max(events,default=-1)+1):
        event=events.get(second,{'starts':0,'completes':0});active+=event['starts']-event['completes'];peak=max(peak,active);timeline.append({'second':second,**event,'inflight_at_second_end':active})
    (out/'timeline.json').write_text(json.dumps(timeline))
    summary={'requests':len(rows),'successes':len(successes),'business_success_rate':len(successes)/len(rows) if rows else 0,
             'successful_rps':len(successes)/seconds if seconds else 0,'elapsed_seconds':seconds,
             'success_e2e_ms':percentiles([int(x['elapsed']) for x in successes]),'all_e2e_ms':percentiles([int(x['elapsed']) for x in rows]),
             'failures':[{'code':x['responseCode'],'error':x.get('business_error'),'elapsed':x['elapsed']} for x in failures],
             'jmeter_exit_code':r.returncode,'source_unchanged':before==source_identity(),'answer_chars':percentiles([int(x.get('answer_chars') or 0) for x in successes]),
             'phases':phases,'sampled_peak_inflight':peak,'tail_after_injection_seconds':max(0,(max([int(x['timeStamp'])+int(x['elapsed']) for x in rows],default=origin)-origin)/1000-offset) if args.model!='closed' else None,
             'per_employee':{person['user_id']:{'requests':sum(x.get('employee_id')==person['user_id'] for x in rows),'successes':sum(x.get('employee_id')==person['user_id'] for x in successes)} for person in people[:args.users]}}
    (out/'summary.json').write_text(json.dumps(summary,indent=2));print(json.dumps(summary))
    return 0 if rows and not failures and r.returncode==0 and summary['source_unchanged'] else 1


if __name__=='__main__':raise SystemExit(main())
