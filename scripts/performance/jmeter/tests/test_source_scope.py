import run


def test_async_parser_code_is_included_but_generated_data_is_not(tmp_path, monkeypatch):
    package = tmp_path/'data-pipeline/parsers'
    package.mkdir(parents=True)
    parser = package/'registry.py'
    parser.write_text('PARSER_VERSION = 1\n')
    (package/'sample.pdf').write_bytes(b'not source code')
    monkeypatch.setattr(run, 'ROOT', tmp_path)
    assert parser in run.source_files()
    assert package/'sample.pdf' not in run.source_files()
    assert parser not in run.source_files('context-read')
