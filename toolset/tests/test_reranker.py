import pytest
from retrieval.reranker import rerank
from tool_layer.search_tool import SearchTool


def test_ranking_preserves_evidence_and_retrieval_scores(monkeypatch):
    monkeypatch.setenv('RERANK_ENABLED', 'true')
    rows = [{'doc_id': 'allowed', 'chunk_text': 'Introduction', 'score': .9},
            {'doc_id': 'allowed', 'chunk_text': 'The eight stop conditions', 'score': .4}]
    result = rerank('List stop conditions', rows, 1, predictor=lambda pairs: [-2, 5])
    assert result[0]['chunk_text'] == rows[1]['chunk_text']
    assert result[0]['score'] == .4 and result[0]['rerank_score'] == 5
    assert result[0]['retrieval_rank'] == 2
    assert 'rerank_score' not in rows[1]


def test_duplicate_suppression_keeps_distinct_source_provenance(monkeypatch):
    monkeypatch.setenv('RERANK_ENABLED', 'true')
    rows = [{'doc_id': 'one', 'version_id': 'v1', 'chunk_text': 'Same', 'score': .8},
            {'doc_id': 'one', 'version_id': 'v1', 'chunk_text': 'Same', 'score': .7},
            {'doc_id': 'two', 'version_id': 'v1', 'chunk_text': 'Same', 'score': .6}]
    result = rerank('Question', rows, 5, predictor=lambda pairs: [2, 1])
    assert [r['doc_id'] for r in result] == ['one', 'two']


def test_invalid_scores_are_visible_degradation(monkeypatch):
    monkeypatch.setenv('RERANK_ENABLED', 'true')
    rows = [{'doc_id': 'one', 'chunk_text': 'Original', 'score': .8}]
    result = rerank('Question', rows, 5, predictor=lambda pairs: [float('nan')])
    assert result[0]['rerank_status'] == 'degraded'
    assert result[0]['chunk_text'] == 'Original'


def test_tool_normalizes_scope_before_model_and_requests_twenty(monkeypatch, tmp_path):
    import json
    monkeypatch.setenv('RERANK_ENABLED', 'true')
    class Backend:
        def search(self, query, top_k, mode, filters):
            assert top_k == 20
            return [{'doc_id': name, 'chunk_index': 0, 'chunk_text': name, 'score': 1}
                    for name in ['allowed', 'denied']]
    seen = []
    (tmp_path/'allowed.json').write_text(json.dumps({'doc_id':'allowed','content':'allowed',
        'chunks':[{'index':0,'chunk_id':'allowed_chunk_0','text':'allowed'}]}), encoding='utf-8')
    def rank(query, rows, top_k):
        seen.extend(rows)
        return rows[:top_k]
    monkeypatch.setattr('tool_layer.search_tool.rerank', rank)
    result = SearchTool(backend=Backend(), documents_dir=str(tmp_path)).search_direct(
        'Question', filters={'doc_ids': ['allowed']})
    assert [r['doc_id'] for r in seen] == ['allowed']
    assert [r['doc_id'] for r in result] == ['allowed']


def test_returned_old_chunk_is_sent_to_the_reranker(monkeypatch, tmp_path):
    import json
    monkeypatch.setenv('RERANK_ENABLED', 'true')
    (tmp_path/'doc.json').write_text(json.dumps({'doc_id':'doc','content':'Current',
        'chunks':[{'index':0,'chunk_id':'doc_chunk_0','text':'Current'}]}), encoding='utf-8')
    class Backend:
        def search(self, *args, **kwargs):
            return [{'doc_id':'doc','chunk_index':0,'chunk_text':'Stale','score':1}]
    monkeypatch.setattr('tool_layer.search_tool.rerank', lambda q, rows, k: rows)
    tool=SearchTool(backend=Backend(), documents_dir=str(tmp_path))
    monkeypatch.setattr(tool, '_load_document_meta', lambda *_: pytest.fail('Search must not read documents'))
    result=tool.search_direct('Question')
    assert result[0]['chunk_text']=='Stale'
    assert result[0]['read_status']=='indexed_chunk'


def test_mixed_source_pool_preserves_original_objects_and_lineage(monkeypatch):
    from types import SimpleNamespace
    from retrieval.evidence_ranking import rank_evidence
    monkeypatch.setenv('RERANK_ENABLED', 'true')
    one = SimpleNamespace(source_type='knowledge', doc_id='same', version_id='v1',
        content='Enterprise fact', title='Enterprise', score=.8, content_hash='hash-one')
    two = SimpleNamespace(source_type='personal', doc_id='same', version_id='v2',
        content='Private fact', title='Personal', score=.9, content_hash='hash-two')
    def rank(query, rows, top_k):
        assert {r['doc_id'] for r in rows} == {'knowledge:same', 'personal:same'}
        return list(reversed(rows))[:top_k]
    monkeypatch.setattr('retrieval.evidence_ranking.rerank', rank)
    result = rank_evidence('Question', [one, two], 2)
    assert result == [two, one]
    assert result[0] is two and result[0].content_hash == 'hash-two'


def test_authorization_failure_is_never_converted_to_fallback(monkeypatch):
    from retrieval.reranker import BEFORE_RERANK
    monkeypatch.setenv('RERANK_ENABLED', 'true')
    def deny(rows):raise PermissionError('revoked')
    token = BEFORE_RERANK.set(deny)
    try:
        with pytest.raises(PermissionError, match='revoked'):
            rerank('Question', [{'doc_id':'denied','chunk_text':'Secret','score':1}], 5,
                   predictor=lambda pairs: pytest.fail('model must not see denied text'))
    finally:
        BEFORE_RERANK.reset(token)


def test_identical_values_in_different_rows_or_sections_remain_separate(monkeypatch):
    monkeypatch.setenv('RERANK_ENABLED', 'true')
    rows = [{'doc_id':'report','version_id':'v1','chunk_text':'Revenue: 100','score':.9,
             'section_path':['2025'],'locator':{'row_start':1,'row_end':1}},
            {'doc_id':'report','version_id':'v1','chunk_text':'Revenue: 100','score':.8,
             'section_path':['2026'],'locator':{'row_start':2,'row_end':2}}]
    result = rerank('What is the revenue in 2026?', rows, 2, predictor=lambda pairs:[-1,4])
    assert [r['section_path'] for r in result] == [['2026'],['2025']]


def test_revocation_during_lock_wait_is_rechecked_before_predict(monkeypatch):
    from types import SimpleNamespace
    import retrieval.reranker as module
    monkeypatch.setenv('RERANK_ENABLED','true')
    monkeypatch.setenv('RERANK_CONCURRENCY','1')
    state={'allowed':True,'released':False}
    class Lock:
        def acquire(self,blocking=False):
            assert blocking is False
            state['allowed']=False
            return False
        def locked(self):return False
        def release(self):state['released']=True
    model=SimpleNamespace(tokenizer=lambda *a,**k:{'input_ids':[1,2]},
                          predict=lambda *a,**k:pytest.fail('Revoked evidence must not enter model'))
    monkeypatch.setattr(module,'_INFERENCE_LOCK',Lock())
    monkeypatch.setattr(module,'_load_model',lambda *a:model)
    def check(rows):
        if not state['allowed']:raise PermissionError('revoked while queued')
    token=module.BEFORE_RERANK.set(check)
    try:
        with pytest.raises(PermissionError,match='queued'):
            module.rerank('Question',[{'doc_id':'doc','chunk_text':'Original','score':1}],1)
    finally:
        module.BEFORE_RERANK.reset(token)
    # Revocation after a failed claim is found before borrowing the model.
    assert not state['released']


@pytest.mark.parametrize('threads,batch', [(2, 8), (4, 16), (8, 32)])
def test_batch_config_and_actual_threads_are_observed_before_predict(monkeypatch, threads, batch):
    import sys
    from types import SimpleNamespace
    import retrieval.reranker as module
    from runtime_support.performance import CURRENT, Observation
    monkeypatch.setenv('RERANK_ENABLED', 'true')
    monkeypatch.setenv('RERANK_DEVICE', 'cpu')
    monkeypatch.setenv('RERANK_CPU_THREADS', str(threads))
    monkeypatch.setenv('RERANK_BATCH_SIZE', str(batch))
    events = []
    # Report the runtime value, even when it differs from configured intent.
    monkeypatch.setitem(sys.modules, 'torch', SimpleNamespace(get_num_threads=lambda: 24))
    def predict(pairs, **kwargs):
        events.append(('predict', kwargs['batch_size']))
        return [1.]
    monkeypatch.setattr(module, '_load_model', lambda *a: SimpleNamespace(
        tokenizer=lambda *a, **k: {'input_ids': [1]}, predict=predict))
    token = module.BEFORE_RERANK.set(lambda rows: events.append(('sources', len(rows))))
    observation = Observation()
    trace_token = CURRENT.set(observation)
    try:
        result = module.rerank('Question', [{'doc_id':'doc', 'chunk_text':'Original', 'score':1}], 1)
    finally:
        CURRENT.reset(trace_token)
        module.BEFORE_RERANK.reset(token)
    assert events == [('sources', 1), ('sources', 1), ('predict', batch)]
    assert result[0]['rerank_status'] == 'completed'
    assert observation.snapshot()['counts']['reranker.effective_cpu_threads'] == 24
    assert observation.snapshot()['counts']['reranker.configured_cpu_threads'] == threads


@pytest.mark.parametrize('name,value', [('RERANK_BATCH_SIZE', '0'), ('RERANK_CPU_THREADS', '33'),
                                      ('RERANK_BATCH_SIZE', 'invalid')])
def test_invalid_inference_config_does_not_silently_degrade(monkeypatch, name, value):
    monkeypatch.setenv('RERANK_ENABLED', 'true')
    monkeypatch.setenv(name, value)
    with pytest.raises(ValueError):
        rerank('Question', [{'doc_id':'doc', 'chunk_text':'Original'}], 1, predictor=lambda pairs: [1.])


