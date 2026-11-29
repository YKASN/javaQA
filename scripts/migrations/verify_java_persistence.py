"""Read-only real-data parity: Java authority, database BM25, Java Milvus versus explicit legacy inputs.

No generation model, external scoring, simulated answers or source exports are produced.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sys

ROOT=Path(__file__).resolve().parents[2]
sys.path[:0]=[str(ROOT/'agent'),str(ROOT/'toolset'),str(ROOT/'data-pipeline')]

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--legacy-bm25',required=True,type=Path)
    parser.add_argument('--actor',required=True)
    parser.add_argument('--output',required=True,type=Path)
    args=parser.parse_args()
    if args.output.exists():raise FileExistsError('Use a new immutable evidence record')
    from backend_data.client import request
    from backend_data.lexical import index
    from runtime_support.content_cache import actor_scope
    from runtime_support.search_scope import SEARCH_DOCUMENTS
    from agent.service.backend_authority import BackendAuthority
    from retrieval.bm25_index import BM25Index
    scope=BackendAuthority().search_scope(args.actor)
    old=BM25Index.load_from_file(str(args.legacy_bm25))
    questions=['What is the weekly report process?','How does the Agent retrieve documents?',
               'What are the project delivery milestones?','How are document attachments processed?']
    checks=[]
    with actor_scope(args.actor):
        token=SEARCH_DOCUMENTS.set(tuple(scope['allowed_doc_ids']))
        try:
            current=index()
            for question in questions:
                expected=old.search(question,top_k=5,filters={'doc_ids':scope['allowed_doc_ids']})
                actual=current.search(question,top_k=5,filters={'doc_ids':scope['allowed_doc_ids']})
                left=[(row['doc_id'],row['chunk_id']) for row in expected];right=[(row['doc_id'],row['chunk_id']) for row in actual]
                delta=max((abs(a['score']-b['score']) for a,b in zip(expected,actual)),default=0)
                checks.append({'query_sha256':hashlib.sha256(question.encode()).hexdigest(),'top5_equal':left==right,'max_bm25_delta':delta})
                if left!=right or delta>1e-9:raise RuntimeError('BM25_parity_mismatch')
        finally:SEARCH_DOCUMENTS.reset(token)
    from pymilvus import connections,Collection
    alias='persistence_parity_readonly';connections.connect(alias=alias,host=os.environ['LEGACY_MILVUS_HOST'],port=os.environ['LEGACY_MILVUS_PORT'])
    vector_checks=[]
    try:
        collection=Collection(os.environ['LEGACY_MILVUS_COLLECTION'],using=alias);collection.load()
        rows=collection.query(expr='doc_id in '+json.dumps(scope['allowed_doc_ids']),output_fields=['embedding'],limit=3,consistency_level='Strong')
        for row in rows:
            vector=[float(number) for number in row['embedding']]
            hits=collection.search(data=[vector],anns_field='embedding',param={'metric_type':'IP','params':{'ef':64}},limit=5,
                expr='doc_id in '+json.dumps(scope['allowed_doc_ids']),output_fields=['doc_id','chunk_id'])
            expected={(hit.entity.get('doc_id'),hit.entity.get('chunk_id')):float(hit.distance) for hit in hits[0]}
            actual=request('POST','/internal/python/data/vectors/evidence/search',body={'user_id':args.actor,'vector':vector,'top_k':5,'filters':{'doc_ids':scope['allowed_doc_ids']}})['rows']
            observed={(item['doc_id'],item['chunk_id']):item['score'] for item in actual}
            equal=set(expected)==set(observed)
            delta=max((abs(score-observed.get(key,float('inf'))) for key,score in expected.items()),default=0)
            vector_checks.append({'top5_equal':equal,'max_score_delta':delta})
            if not equal or delta>1e-5:raise RuntimeError('vector_search_parity_mismatch')
    finally:connections.disconnect(alias)
    result={'contract':'java-persistence-parity-v1','authorized_documents':len(scope['allowed_doc_ids']),
            'database_chunks':current.chunk_count,'bm25_queries':checks,'vector_queries':vector_checks,'generation_calls':0}
    with args.output.open('x',encoding='utf-8') as stream:json.dump(result,stream,indent=2);stream.write('\n')
    print(json.dumps(result))

if __name__=='__main__':main()
