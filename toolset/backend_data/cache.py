"""Small compatibility client: Redis connections and atomic operations stay in Java."""
from .client import request

class JavaCache:
    def get(self, key):
        result=request('POST','/internal/python/data/cache',body={'operation':'get','key':key})
        return result.get('value')
    def set(self, key, value, *, ex=None, px=None, nx=False):
        result=request('POST','/internal/python/data/cache',body={'operation':'set','key':key,'value':value,'ttl_ms':px or (ex or 60)*1000,'nx':nx})
        return result['stored']
    def delete(self, key):
        return request('POST','/internal/python/data/cache',body={'operation':'delete','key':key})['deleted']
    def eval(self, script, count, key, expected):
        return request('POST','/internal/python/data/cache',body={'operation':'release','key':key,'expected':expected})['deleted']
