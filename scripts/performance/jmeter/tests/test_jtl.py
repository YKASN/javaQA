import csv
import pytest
from jtl import MAX_FIELD_BYTES, read_rows


def write_jtl(path, value):
    with path.open('w', encoding='utf-8-sig', newline='') as stream:
        writer=csv.DictWriter(stream, fieldnames=['label','perf_observation_b64'])
        writer.writeheader()
        writer.writerow(dict(label='probe',perf_observation_b64=value))


def test_legitimate_large_observations_are_preserved_and_limit_restored(tmp_path):
    path=tmp_path/'results.jtl'
    value='a'*(131072+196)
    write_jtl(path,value)
    previous=csv.field_size_limit(131072)
    try:
        assert read_rows(path)[0]['perf_observation_b64']==value
        assert csv.field_size_limit()==131072
    finally:csv.field_size_limit(previous)


def test_oversized_field_fails_instead_of_truncation_and_restores_limit(tmp_path):
    path=tmp_path/'results.jtl'
    write_jtl(path,'a'*(MAX_FIELD_BYTES+1))
    previous=csv.field_size_limit()
    with pytest.raises(csv.Error,match='field larger'):read_rows(path)
    assert csv.field_size_limit()==previous
