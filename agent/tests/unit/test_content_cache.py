import json
from pathlib import Path

import pytest
from runtime_support import content_cache as cache
from runtime_support.static_resources import publish,resource,ResourceUnavailable
from tool_layer.search_tool import SearchTool


class MemoryRedis:
    def __init__(self):self.data={};self.ttl={};self.now=0;self.writes=0
    def get(self,key):
        if self.ttl.get(key,10**10)<=self.now:self.data.pop(key,None)
        return self.data.get(key)
    def set(self,key,value,ex=None,px=None,nx=False):
        if nx and self.get(key) is not None:return False
        self.data[key]=value;self.ttl[key]=self.now+(ex if ex else (px or 0)/1000);self.writes+=1;return True
    def delete(self,key):self.data.pop(key,None)
    def eval(self,script,count,key,owner):
        if self.get(key)==owner:self.delete(key)


@pytest.fixture
def cached(monkeypatch):
    client=MemoryRedis()
    for name in ('MEMORY_CACHE_ENABLED','RAG_CACHE_ENABLED','KNOWLEDGE_CACHE_ENABLED','STATIC_CACHE_ENABLED','STATIC_RESOURCES_DB_ENABLED'):monkeypatch.setenv(name,'false')
    monkeypatch.setenv('RAG_CACHE_ENABLED','true');monkeypatch.setenv('KNOWLEDGE_CACHE_ENABLED','true')
    monkeypatch.setenv('REDIS_CACHE_URL','redis://cache.test.invalid:6379/0')
    monkeypatch.setenv('CACHE_SIGNING_KEY','test-only-signing-key-with-32-characters')
    monkeypatch.setenv('RUNTIME_NAMESPACE','cache-unit-tests')
    monkeypatch.setattr(cache,'_client',lambda *_:client)
    cache._retry_after.clear()
    yield client
    cache._retry_after.clear()


def test_hit_expiry_signature_and_resource_key_binding(cached):
    calls=[]
    def load():calls.append(1);return {'value':'Authoritative content.'}
    assert cache.get_or_load('rag',{'user':'alice'},load)=={'value':'Authoritative content.'}
    calls.clear()
    cache.get_or_load('rag',{'user':'alice'},load)
    assert calls==[]
    key=cache.key_for('rag',{'user':'alice'})
    cached.data[key]=cached.data[key].replace('Authoritative','Injected')
    cache.get_or_load('rag',{'user':'alice'},load)
    assert calls==[1]
    other=cache.key_for('rag',{'user':'bob'})
    cached.data[other]=cached.data[key]
    cache.get_or_load('rag',{'user':'bob'},load)
    assert len(calls)==2
    cached.now=61
    cache.get_or_load('rag',{'user':'alice'},load)
    assert len(calls)==3
    assert all('alice' not in key and 'bob' not in key for key in cached.data)


def test_outage_loader_errors_and_degraded_results_are_not_cached(cached,monkeypatch):
    def unavailable(_):raise ConnectionError('Disconnected')
    monkeypatch.setattr(cached,'get',unavailable)
    assert cache.get_or_load('rag','outage',lambda:['Fresh fallback'])==['Fresh fallback']
    assert cache.metrics()['rag:error']>=1


def test_partial_and_failed_loads_are_not_cached(cached):
    def partial():cache.skip_write();return ['Fallback candidate']
    assert cache.get_or_load('rag','partial',partial)==['Fallback candidate']
    assert cache.key_for('rag','partial') not in cached.data
    def broken():raise ValueError('Backend unavailable')
    with pytest.raises(ValueError):cache.get_or_load('rag','broken',broken)
    assert cache.key_for('rag','broken') not in cached.data


class Backend:
    cache_identity='counting-fixture-v1'
    def __init__(self):self.calls=0
    def search(self,query,**kwargs):
        self.calls+=1
        return [{'doc_id':'doc','chunk_index':0,'text':'Retention is seven years.','score':1,'source_version':'1'}]


def document(folder):
    path=folder/'doc.json'
    path.write_text(json.dumps({'doc_id':'doc','title':'Retention Policy','source_version':'1','content':'Retention is seven years.',
        'chunks':[{'index':0,'chunk_id':'doc_chunk_0','text':'Retention is seven years.'}]}),'utf-8')
    return path


def test_repeated_recall_skips_backend_but_isolates_scope_mode_topk_and_generation(cached,tmp_path,monkeypatch):
    path=document(tmp_path);backend=Backend();tool=SearchTool(backend=backend,documents_dir=str(tmp_path))
    def search(**kwargs):return tool.search_direct('What is the retention period?',filters={'doc_ids':['doc']},**kwargs)
    with cache.actor_scope('alice'):
        first=search(mode='vector',top_k=2);second=search(mode='vector',top_k=2)
        assert backend.calls==1 and first[0]['chunk_text']==second[0]['chunk_text']
        search(mode='bm25',top_k=2);search(mode='vector',top_k=3)
        assert backend.calls==3
        monkeypatch.setenv('RAG_CACHE_INDEX_VERSION','new-index');search(mode='vector',top_k=2)
        assert backend.calls==4
        payload=json.loads(path.read_text('utf-8'));payload['source_version']='2';path.write_text(json.dumps(payload),'utf-8')
        assert search(mode='vector',top_k=2)[0]['source_version']=='1'  # Saved chunk metadata, not the current file.
        assert backend.calls==5
    with cache.actor_scope('bob'):search(mode='vector',top_k=2)
    assert backend.calls==6
    # Unknown/anonymous actors never use shared recall caches.
    search(mode='vector',top_k=2);search(mode='vector',top_k=2)
    assert backend.calls==8


def test_java_resources_bind_version_digest_and_fail_closed(cached, monkeypatch):
    import hashlib
    import backend_data.client
    records = {}
    offline = False
    def java(method, path, **kwargs):
        if offline:
            raise RuntimeError('java unavailable')
        name = path.rsplit('/',1)[1]
        if method == 'PUT':
            previous=records.get(name)
            if previous and kwargs['body'].get('only_missing'):
                return {'stored':False}
            payload=json.dumps(kwargs['body']['value'],separators=(',',':'),ensure_ascii=False)
            records[name]={'found':True,'payload':payload,'content_hash':hashlib.sha256(payload.encode()).hexdigest(),'revision':previous['revision']+1 if previous else 1}
            return {'stored':True}
        return records.get(name, {'found':False})
    monkeypatch.setattr(backend_data.client,'request',java)
    monkeypatch.setenv('STATIC_RESOURCES_DB_ENABLED','true');monkeypatch.setenv('STATIC_CACHE_ENABLED','true')
    publish('prompt.fixture','prompt','Answer only from verified sources.')
    assert resource('prompt.fixture','Built-in default')=='Answer only from verified sources.'
    records['prompt.fixture']['payload']='corrupt'
    assert resource('prompt.fixture','Built-in default')=='Answer only from verified sources.'
    publish('prompt.fixture','prompt','Use the current verified source revision.')
    assert resource('prompt.fixture','Built-in default')=='Use the current verified source revision.'
    publish('prompt.fixture','prompt','Do not overwrite',only_missing=True)
    assert resource('prompt.fixture','Built-in default')=='Use the current verified source revision.'
    publish('business.constants','constants',{'max_results':5})
    assert resource('business.constants',{},'constants')=={'max_results':5}
    offline=True
    with pytest.raises(ResourceUnavailable):resource('prompt.fixture','Built-in default')
