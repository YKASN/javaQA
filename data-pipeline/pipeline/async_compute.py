"""Pure, short-lived background computations. Java owns jobs, authorization and all stores."""
from contextlib import redirect_stdout
import json
import os
from pathlib import Path
import sys


def document(request, *, embed=None):
    from models.document import Document
    from pipeline.ingestion.preparation import prepare_document
    from pipeline.indexing.vectors import replace_document_vectors
    from backend_data.documents import lexical_rows
    if embed is None:
        from pipeline.indexing.embedder import embed_texts
        batch = max(1, min(32, int(os.getenv('ASYNC_EMBEDDING_BATCH', '8'))))
        def embed(texts):
            return [vector for start in range(0, len(texts), batch) for vector in embed_texts(texts[start:start+batch])]
    size, overlap = request.get('chunk_size', 2000), request.get('overlap', 100)
    if not isinstance(size, int) or not isinstance(overlap, int) or not 128 <= size <= 8000 or not 0 <= overlap < size:
        raise ValueError('invalid_chunk_budget')
    value = prepare_document(Document.model_validate(request['document']), chunk_size=size, overlap=overlap)
    if not value.chunks or len(value.chunks) > 15000:
        raise ValueError('invalid_chunk_count')

    class Collector:
        def __init__(self):
            self.rows = []
            self.collection = self
        def init_collection(self, **kwargs): pass
        def validate_chunk_schema(self): pass
        def delete(self, **kwargs): pass
        def flush(self): pass
        def insert_chunks(self, embeddings, chunk_ids, chunk_texts, doc_ids, chunk_indices,
                          source_urls, titles, spaces, doc_types, **extra):
            names = {'chunk_types': 'chunk_type', 'block_ids': 'block_id', 'table_ids': 'table_id',
                     'page_numbers': 'page_number', 'bbox_jsons': 'bbox_json', 'metadata_jsons': 'metadata_json'}
            for i, vector in enumerate(embeddings):
                self.rows.append({'doc_id': doc_ids[i], 'chunk_id': chunk_ids[i], 'chunk_text': chunk_texts[i],
                                  'chunk_index': chunk_indices[i], 'source_url': source_urls[i], 'title': titles[i],
                                  'space': spaces[i], 'doc_type': doc_types[i], 'embedding': [float(v) for v in vector],
                                  **{names[k]: v[i] for k, v in extra.items()}})
    vectors = Collector()
    replace_document_vectors(value, vectors, embed)
    sections = [s for s in value.sections if s.navigation_text]
    section_vectors = embed([s.navigation_text for s in sections]) if sections else []
    if len(section_vectors) != len(sections):
        raise ValueError('invalid_section_embeddings')
    rows = [{'doc_id': value.doc_id, 'chunk_id': s.id, 'chunk_text': s.navigation_text,
             'chunk_index': i, 'source_url': value.source_url, 'title': s.title, 'space': value.space,
             'doc_type': 'section', 'embedding': [float(v) for v in vector]}
            for i, (s, vector) in enumerate(zip(sections, section_vectors))]
    data = value.model_dump(mode='json')
    return {'document': data, 'lexical_rows': lexical_rows(data), 'evidence': vectors.rows, 'sections': rows}


def main():
    sys.stdin.reconfigure(encoding='utf-8')
    sys.stdout.reconfigure(encoding='utf-8')
    # Bind the process before importing any model/runtime with native thread pools.
    threads = max(1, min(4, int(os.getenv('ASYNC_CPU_THREADS', '2'))))
    os.environ.update({'LOCAL_EMBEDDING_DEVICE': 'cpu', 'EMBEDDING_PROVIDER': 'local',
                       'OMP_NUM_THREADS': str(threads), 'MKL_NUM_THREADS': str(threads),
                       'OPENBLAS_NUM_THREADS': str(threads), 'TOKENIZERS_PARALLELISM': 'false'})
    if os.name == 'nt':
        import ctypes
        kernel = ctypes.windll.kernel32
        kernel.GetCurrentProcess.restype = ctypes.c_void_p
        kernel.GetProcessAffinityMask.argtypes = [ctypes.c_void_p, ctypes.POINTER(ctypes.c_size_t), ctypes.POINTER(ctypes.c_size_t)]
        kernel.SetProcessAffinityMask.argtypes = [ctypes.c_void_p, ctypes.c_size_t]
        process = kernel.GetCurrentProcess()
        process_mask, system_mask = ctypes.c_size_t(), ctypes.c_size_t()
        if not kernel.GetProcessAffinityMask(process, ctypes.byref(process_mask), ctypes.byref(system_mask)):
            raise RuntimeError('cpu_affinity_unavailable')
        cores = [i for i in range(64) if process_mask.value & (1 << i)][:threads]
        if not cores or not kernel.SetProcessAffinityMask(process, ctypes.c_size_t(sum(1 << i for i in cores))):
            raise RuntimeError('cpu_affinity_unavailable')
    elif hasattr(os, 'sched_setaffinity'):
        os.sched_setaffinity(0, sorted(os.sched_getaffinity(0))[:threads])
    if os.name != 'nt':
        import resource
        memory = int(os.getenv('ASYNC_MEMORY_BYTES', str(6*1024**3)))
        resource.setrlimit(resource.RLIMIT_AS, (memory, memory))
    request = json.load(sys.stdin)
    with redirect_stdout(sys.stderr):
        if request['kind'] == 'KB':
            import torch
            torch.set_num_threads(threads)
            result = document(request['input'])
        else:
            raise ValueError('document_jobs_only')
    json.dump(result, sys.stdout, ensure_ascii=False, allow_nan=False)


if __name__ == '__main__':
    main()
