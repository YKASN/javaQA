import pytest
from models.document import Document
from pipeline.confluence.catalog import SourceCatalogClient
from pipeline.ingestion import batch, publication


def document():
    return Document(doc_id='policy',title='Policy',content='Access is granted by the local space policy.',
                    space='RAG',address='',last_updated='1',source_url='https://example.atlassian.net/wiki/spaces/RAG/pages/123/Policy',
                    metadata={'source_type':'confluence_cloud','space_id':'101','version':1})


def test_source_publication_waits_for_lexical_index_and_failure_stays_inactive(monkeypatch,tmp_path):
    events=[]
    class Catalog:
        def __init__(self):self.pending={}
        def stage(self,value):events.append('stage');self.pending[value['doc_id']]='token'
        def commit(self):events.append('commit');self.pending.clear()
    catalog=Catalog();doc=document()
    monkeypatch.setattr('pipeline.confluence.catalog.SourceCatalogClient',lambda:catalog)
    monkeypatch.setattr(batch,'resolve_documents_dir',lambda:tmp_path)
    monkeypatch.setattr(batch,'open_targets',lambda *a,**k:batch.IndexTargets(None,None,False))
    monkeypatch.setattr(batch,'parse_file',lambda _: [doc])
    monkeypatch.setattr(publication,'save_document',lambda *a:events.append('json'))
    monkeypatch.setenv('WIKI_INGEST_ENABLED','false')
    monkeypatch.setattr(batch,'refresh_keyword_index',lambda *a,**k:events.append('bm25'))
    assert batch.run_batch(['policy.md'],documents_dir=tmp_path,strict=True)==[doc]
    assert events==['stage','json','bm25','commit']
    events.clear()
    def failed(*a,**k):events.append('bm25-failed');raise RuntimeError('index failed')
    monkeypatch.setattr(batch,'refresh_keyword_index',failed)
    with pytest.raises(RuntimeError,match='index failed'):
        batch.run_batch(['policy.md'],documents_dir=tmp_path,strict=True)
    assert events==['stage','json','bm25-failed']


def test_failed_same_id_generation_cannot_be_activated_from_older_success(monkeypatch,tmp_path):
    class Catalog:
        def __init__(self):self.pending={};self.commits=[]
        def commit(self):self.commits.append(dict(self.pending))
    catalog=Catalog();doc=document();calls=[]
    monkeypatch.setattr('pipeline.confluence.catalog.SourceCatalogClient',lambda:catalog)
    monkeypatch.setattr(batch,'resolve_documents_dir',lambda:tmp_path)
    monkeypatch.setattr(batch,'open_targets',lambda *a,**k:batch.IndexTargets(None,None,False))
    monkeypatch.setattr(batch,'parse_file',lambda _: [doc])
    monkeypatch.setattr(batch,'refresh_keyword_index',lambda *a,**k:None)
    def index(*a,**k):
        catalog.pending['policy']='new-generation';calls.append(1)
        if len(calls)>1:raise RuntimeError('second generation failed')
        return True
    monkeypatch.setattr(batch,'index_document',index)
    batch.run_batch(['one','two'],documents_dir=tmp_path)
    assert catalog.commits==[{}]


def test_publisher_requires_its_own_key_and_never_infers_grants(monkeypatch):
    monkeypatch.setenv('BACKEND_INTERNAL_TOKEN','a'*32)
    monkeypatch.delenv('BACKEND_CATALOG_TOKEN',raising=False)
    with pytest.raises(RuntimeError,match='not_configured'):SourceCatalogClient()
    monkeypatch.setenv('BACKEND_CATALOG_TOKEN','b'*32)
    client=SourceCatalogClient();calls=[]
    def post(action,body):
        calls.append((action,body))
        return {'tokens':{'policy':'generation'}} if action=='stage' else {'committed':True}
    monkeypatch.setattr(client,'post',post)
    client.stage(document().model_dump(mode='json'));client.commit()
    assert [action for action,_ in calls]==['stage','commit']
    assert calls[0][1]['sources'][0]['space_id']=='101'
    assert calls[0][1]['sources'][0]['title']=='Policy'
    assert calls[0][1]['sources'][0]['space']=='RAG'
    assert 'content' not in calls[0][1]['sources'][0]
