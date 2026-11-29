"""Vector storage RPC adapter. Python owns embeddings and ranking, Java owns Milvus."""
import json
import os
from types import SimpleNamespace
from runtime_support.filtering import matches_filters, matches_normalized_filters, normalize_filters
from .client import actor, request
from runtime_support.search_scope import SEARCH_BUILDS

__all__ = ['MilvusStore', 'matches_filters', 'matches_normalized_filters', 'normalize_filters']

class MilvusStore:
    PROVENANCE_FIELDS = ('chunk_type','block_id','table_id','page_number','bbox_json','metadata_json')
    def __init__(self, host=None, port=None, collection_name=None):
        self.host, self.port = host, port
        self.collection_name = collection_name or os.getenv('MILVUS_COLLECTION', 'document_chunks')
        self.alias = 'sections' if self.collection_name == os.getenv('SECTION_MILVUS_COLLECTION', 'document_sections_bgem3') else 'evidence'
        self.collection = self

    def connect(self):
        return self

    def init_collection(self, collection_name=None, dim=1024):
        request('POST', f'/internal/persistence/vectors/{self.alias}/initialize', publisher=True, body={'dimension': dim})
        return self

    def validate_chunk_schema(self, *args):
        return None  # Java verifies the schema and dimension before writes.

    def insert_chunks(self, embeddings, chunk_ids, chunk_texts, doc_ids, chunk_indices, source_urls=None,
                      titles=None, spaces=None, doc_types=None, collection_name=None, **provenance):
        count = len(embeddings)
        columns = {'chunk_id':chunk_ids,'chunk_text':chunk_texts,'doc_id':doc_ids,'chunk_index':chunk_indices,
                   'source_url':source_urls or ['']*count,'title':titles or ['']*count,
                   'space':spaces or ['']*count,'doc_type':doc_types or ['']*count}
        names = {'chunk_types':'chunk_type','block_ids':'block_id','table_ids':'table_id',
                 'page_numbers':'page_number','bbox_jsons':'bbox_json','metadata_jsons':'metadata_json'}
        for name, values in provenance.items():
            if name not in names:
                raise ValueError('unsupported_vector_column')
            if values is not None:
                columns[names[name]] = values
        if any(len(values)!=count for values in columns.values()):
            raise ValueError('vector_column_length_mismatch')
        rows = [{**{key:values[i] for key,values in columns.items()},'embedding':list(embedding)} for i,embedding in enumerate(embeddings)]
        for start in range(0,count,128):
            request('POST', f'/internal/persistence/vectors/{self.alias}/upsert', publisher=True, body={'rows':rows[start:start+128]})
        return SimpleNamespace(insert_count=count)

    def delete_document_chunks(self, doc_id):
        return self.delete_documents_chunks([doc_id])

    def delete_documents_chunks(self, doc_ids):
        result=request('POST', f'/internal/persistence/vectors/{self.alias}/delete', publisher=True, body={'doc_ids':doc_ids})
        return result['deleted']

    def search_similar(self, query_vector, top_k=5, doc_ids_filter=None, filters=None, **kwargs):
        normalized=normalize_filters(filters)
        if doc_ids_filter is not None:
            normalized['doc_ids']=list(doc_ids_filter)
        result=request('POST', f'/internal/python/data/vectors/{self.alias}/search',
                       body={'user_id':actor(),'vector':list(query_vector),'top_k':top_k,'filters':normalized,'builds':SEARCH_BUILDS.get() or {}})
        return [SimpleNamespace(entity=row,distance=row['score']) for row in result['rows']]

    def delete(self, expr):
        # Compatibility for the current pipeline only. Never forward an arbitrary database expression.
        prefix='doc_id == '
        if not expr.startswith(prefix):
            raise ValueError('unsupported_vector_delete')
        return self.delete_document_chunks(json.loads(expr[len(prefix):]))

    def flush(self):
        return None

def get_file_vector_store():
    raise RuntimeError('personal_library_vector_storage_removed')
