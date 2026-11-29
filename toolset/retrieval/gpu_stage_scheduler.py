"""Short GPU phases: up to eight rerank readers or one query-encoding batch."""
from contextlib import contextmanager
from threading import Condition
import os
import time

class GPUStages:
    def __init__(self, max_rerank=8):
        self.condition=Condition();self.readers=0;self.encoding=False;self.writers=0
        self.max_rerank=max_rerank;self.notifier=None;self.reader_waiters=0;self.read_quota=0
    def set_notifier(self, function):self.notifier=function
    def _notify_models(self):
        if self.notifier is not None:self.notifier()
    def register_reader(self):
        with self.condition:self.reader_waiters+=1
    def reader_started(self):
        with self.condition:
            if self.reader_waiters<1:raise RuntimeError('gpu_reader_waiter_underflow')
            self.reader_waiters-=1
            if self.read_quota:self.read_quota-=1
            if not self.reader_waiters:self.read_quota=0
            self.condition.notify_all()
    def cancel_reader(self):
        with self.condition:
            if self.reader_waiters<1:raise RuntimeError('gpu_reader_waiter_underflow')
            self.reader_waiters-=1;self.read_quota=min(self.read_quota,self.reader_waiters)
            self.condition.notify_all()
        self._notify_models()
    def can_rerank(self):
        with self.condition:return not self.encoding and (self.writers==0 or self.read_quota>0) and self.readers<self.max_rerank
    def try_rerank(self):
        with self.condition:
            if self.encoding or (self.writers and not self.read_quota) or self.readers>=self.max_rerank:return False
            self.readers+=1;return True
    def release_rerank(self):
        with self.condition:
            if self.readers<1:raise RuntimeError('gpu_stage_budget_underflow')
            self.readers-=1;self.condition.notify_all()
        self._notify_models()
    @contextmanager
    def embedding(self, deadline=None):
        acquired=False
        try:
            with self.condition:
                self.writers+=1
                try:
                    while self.readers or self.encoding or (self.read_quota and self.reader_waiters):
                        remaining=None if deadline is None else deadline-time.monotonic()
                        if remaining is not None and remaining<=0:raise TimeoutError('gpu_embedding_deadline_exceeded')
                        self.condition.wait(timeout=remaining)
                    if deadline is not None and time.monotonic()>=deadline:raise TimeoutError('gpu_embedding_deadline_exceeded')
                    self.encoding=True;acquired=True
                finally:
                    self.writers-=1;self.condition.notify_all()
            yield
        finally:
            if acquired:
                with self.condition:
                    self.encoding=False;self.read_quota=min(self.max_rerank,self.reader_waiters);self.condition.notify_all()
            self._notify_models()
    def snapshot(self):
        with self.condition:return dict(rerank_active=self.readers,embedding_active=self.encoding,embedding_waiting=self.writers,rerank_waiting=self.reader_waiters,rerank_quota=self.read_quota)

GPU_STAGES=GPUStages()

def scheduling_enabled():
    return (os.getenv('GPU_STAGE_SCHEDULING_ENABLED','false').lower()=='true'
        and os.getenv('QUERY_EMBEDDING_BATCH_ENABLED','false').lower()=='true'
        and os.getenv('LOCAL_EMBEDDING_DEVICE','cpu').startswith('cuda')
        and os.getenv('RERANK_DEVICE','cpu').startswith('cuda'))
