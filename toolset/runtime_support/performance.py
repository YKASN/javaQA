"""Bounded, request-local numeric spans. Only explicit performance routes activate it."""
from contextlib import contextmanager
from contextvars import ContextVar
from functools import wraps
from threading import Lock
from time import perf_counter

CURRENT = ContextVar('performance_observation', default=None)
PARENT = ContextVar('performance_span_parent', default=None)


class Observation:
    def __init__(self, limit=2048):
        self.started = perf_counter()
        self.limit = limit
        self.lock = Lock()
        self.spans = []
        self.counts = {}
        self.dropped = 0

    def snapshot(self):
        with self.lock:
            spans = [dict(s) for s in self.spans]
            counts = dict(self.counts)
            dropped = self.dropped
        # Child intervals may overlap in a thread pool. Subtract their UNION,
        # never the sum of parallel worker durations, from a parent's wall time.
        children = {}
        for child in spans:
            children.setdefault(child['parent'], []).append(child)
        for s in spans:
            end = s['start_ms'] + s['duration_ms']
            intervals = sorted((max(s['start_ms'], c['start_ms']), min(end, c['start_ms']+c['duration_ms']))
                               for c in children.get(s['id'], []))
            covered, last = 0., s['start_ms']
            for start, finish in intervals:
                covered += max(0., finish-max(start, last))
                last = max(last, finish)
            s['self_ms'] = round(max(0., s['duration_ms']-covered), 3)
        return dict(version=1, elapsed_ms=round((perf_counter()-self.started)*1000, 3),
                    spans=spans, counts=counts, dropped_spans=dropped)


def count(name, amount=1):
    observation = CURRENT.get()
    if observation is not None:
        with observation.lock:
            # Names are code-defined; values must never contain query/source/identity data.
            observation.counts[name] = observation.counts.get(name, 0) + amount


@contextmanager
def span(name):
    observation = CURRENT.get()
    if observation is None:
        yield
        return
    with observation.lock:
        if len(observation.spans) >= observation.limit:
            observation.dropped += 1
            item = None
        else:
            item = dict(id=len(observation.spans), parent=PARENT.get(), name=name,
                        start_ms=(perf_counter()-observation.started)*1000, duration_ms=0., failed=False)
            observation.spans.append(item)
    if item is None:
        yield
        return
    token = PARENT.set(item['id'])
    started = perf_counter()
    try:
        yield
    except BaseException:
        item['failed'] = True
        raise
    finally:
        item['duration_ms'] = round((perf_counter()-started)*1000, 3)
        item['start_ms'] = round(item['start_ms'], 3)
        PARENT.reset(token)


def observe(name):
    def decorate(function):
        @wraps(function)
        def wrapped(*args, **kwargs):
            if CURRENT.get() is None:
                return function(*args, **kwargs)
            with span(name):
                return function(*args, **kwargs)
        return wrapped
    return decorate
