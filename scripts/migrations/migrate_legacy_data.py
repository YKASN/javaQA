"""Explicit, resumable legacy import into Java-owned databases. Never deletes source data.

Only this migration tool may load the old Milvus client. Runtime Python has no database drivers.
Run after the Java offline H2/business/blob import; provide the two Java service tokens via environment.
"""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import struct
import sys

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT/'toolset'), str(ROOT/'data-pipeline')]
from backend_data.client import request
from backend_data.documents import save_document


def allowed_source(path):
    path=path.resolve()
    forbidden=(ROOT.parent/'Q&A/AI-QA-Assistant').resolve()
    if path==forbidden or path.is_relative_to(forbidden) or not path.is_relative_to(ROOT):
        raise ValueError('Only this project runtime can be imported; the original checkout is forbidden')
    return path


def digest(data):
    return hashlib.sha256(data).hexdigest()


def vector_digest(rows):
    checksum=hashlib.sha256()
    for row in sorted(rows,key=lambda item:(item['doc_id'],item['chunk_id'])):
        checksum.update(json.dumps([row['doc_id'],row['chunk_id']],separators=(',',':')).encode())
        for number in row['embedding']:
            checksum.update(struct.pack('<f',float(number)))
    return checksum.hexdigest()


def migrate(documents, archive_directory=None, *, vectors=False, department_policy=None):
    report={'contract':'java-persistence-migration-v1','documents':0,'chunks':0,'sections':0,'archived_files':0,'archived_bytes':0,'vectors':{}}
    if department_policy is not None:
        policy=json.loads(allowed_source(department_policy).read_text(encoding='utf-8-sig'))
        endpoint='/internal/persistence/objects/configuration/department-access'
        previous=request('GET',endpoint,publisher=True)
        if previous is not None and previous['value']!=policy:raise RuntimeError('department_policy_configuration_conflict')
        request('PUT',endpoint,publisher=True,body={'value':policy,'only_missing':True})
        if request('GET',endpoint,publisher=True)['value']!=policy:raise RuntimeError('department_policy_roundtrip_mismatch')
        report['department_policy_sha256']=digest(json.dumps(policy,sort_keys=True,separators=(',',':')).encode())
    originals=[]
    for path in sorted(allowed_source(documents).glob('*.json')):
        raw=path.read_bytes();document=json.loads(raw)
        if document.get('doc_id')!=path.stem:
            raise ValueError('document_identity_mismatch')
        result=save_document(path.stem,document)
        stored=request('GET','/internal/persistence/documents/'+path.stem,publisher=True)
        if stored['document']!=document:
            raise RuntimeError('document_roundtrip_mismatch')
        originals.append(document)
        report['documents']+=1;report['chunks']+=len(document.get('chunks',[]));report['sections']+=len(document.get('sections',[]))
    report['document_fingerprint']=digest(json.dumps(originals,sort_keys=True,separators=(',',':'),ensure_ascii=False).encode())
    print(json.dumps({'phase':'documents_verified','documents':report['documents'],'chunks':report['chunks'],'sections':report['sections']}),flush=True)
    if archive_directory:
        archive=allowed_source(archive_directory)
        inventory=hashlib.sha256()
        for path in sorted(archive.rglob('*')):
            if not path.is_file() or path.is_symlink() or any(part in {'models','__pycache__','.git'} for part in path.parts):
                continue
            if path.name.startswith('.env') or path.suffix in {'.pem','.key'}:
                raise ValueError('configuration_or_secret_file_in_data_input')
            content=path.read_bytes();relative=path.relative_to(archive).as_posix()
            identity=digest((relative+'\0'+digest(content)).encode());key='legacy:'+identity
            result=request('PUT','/internal/persistence/blobs/'+key,publisher=True,raw=content,metadata={'kind':'retired_data_archive','legacy_relative_path':relative})
            head=request('GET','/internal/persistence/blobs/'+key,publisher=True)
            if result['sha256']!=digest(content) or head['content_hash']!=digest(content) or head['size_bytes']!=len(content):
                raise RuntimeError('legacy_binary_roundtrip_mismatch')
            inventory.update(relative.encode());inventory.update(bytes.fromhex(digest(content)))
            report['archived_files']+=1;report['archived_bytes']+=len(content)
        report['archived_fingerprint']=inventory.hexdigest()
        print(json.dumps({'phase':'retired_binary_archive_verified','files':report['archived_files'],'bytes':report['archived_bytes']}),flush=True)
    if vectors:
        # Read-only legacy client is isolated to this explicit import command.
        from pymilvus import connections, Collection, utility
        alias='javaqa_readonly_migration'
        connections.connect(alias=alias,host=os.environ['LEGACY_MILVUS_HOST'],port=os.environ['LEGACY_MILVUS_PORT'])
        ids=[item['doc_id'] for item in originals]
        try:
            for target,variable in [('evidence','LEGACY_MILVUS_COLLECTION'),('sections','LEGACY_SECTION_MILVUS_COLLECTION')]:
                if not utility.has_collection(os.environ[variable],using=alias):
                    if target=='evidence':raise RuntimeError('required_source_vector_collection_missing')
                    report['vectors'][target]={'source_present':False,'count':0,'structured_sections_in_mysql':report['sections'],'new_embeddings_generated':False}
                    print(json.dumps({'phase':'optional_source_collection_absent','alias':target,'structured_sections_in_mysql':report['sections']}),flush=True)
                    continue
                collection=Collection(os.environ[variable],using=alias);collection.load()
                rows=collection.query(expr='doc_id in '+json.dumps(ids),output_fields=['*'],limit=16384,consistency_level='Strong')
                if len(rows)>=16000:raise RuntimeError('explicit_large_collection_migration_required')
                for row in rows:
                    row.pop('id',None)
                    row['embedding']=[float(number) for number in row['embedding']]
                    row['chunk_index']=int(row.get('chunk_index',0))
                for offset in range(0,len(rows),128):
                    request('POST',f'/internal/persistence/vectors/{target}/upsert',publisher=True,body={'rows':rows[offset:offset+128]})
                actual=[]
                for offset in range(0,16000,500):
                    page=request('GET',f'/internal/persistence/vectors/{target}/export',publisher=True,params={'offset':offset})['rows']
                    actual.extend(page)
                    if len(page)<500:break
                if len(actual)!=len(rows) or vector_digest(actual)!=vector_digest(rows):
                    raise RuntimeError('vector_roundtrip_mismatch_'+target)
                report['vectors'][target]={'count':len(rows),'float32_sha256':vector_digest(rows),'verified':True}
                print(json.dumps({'phase':'vector_verified','alias':target,**report['vectors'][target]}),flush=True)
        finally:
            connections.disconnect(alias)
    return report


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--documents',type=Path,required=True)
    parser.add_argument('--archive-directory',type=Path)
    parser.add_argument('--vectors',action='store_true')
    parser.add_argument('--department-policy',type=Path)
    parser.add_argument('--output',type=Path,required=True)
    args=parser.parse_args()
    if args.output.exists():raise FileExistsError('Choose a new output record; history is immutable')
    report=migrate(args.documents,args.archive_directory,vectors=args.vectors,department_policy=args.department_policy)
    args.output.parent.mkdir(parents=True,exist_ok=True)
    with args.output.open('x',encoding='utf-8') as stream:json.dump(report,stream,ensure_ascii=False,indent=2);stream.write('\n')
    print(json.dumps(report,ensure_ascii=False))


if __name__=='__main__':main()
