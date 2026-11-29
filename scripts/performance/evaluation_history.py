"""Freeze evaluation evidence and append a versioned, content-free history record."""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import zipfile

ROOT = Path(__file__).resolve().parents[2]
HISTORY = ROOT / 'docs/testing/performance/history'
ARCHIVES = ROOT / 'artifacts/performance/archives'
RAW_SUFFIXES = {'.json', '.jsonl', '.jtl', '.csv', '.log', '.prom', '.txt', '.zip', '.jar', '.md'}


def sha256(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def load_json(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def register(*, evaluation_id, label, kind, outcome, policy, change, artifacts,
             notes='', reports=(), previous_id=None, root=ROOT):
    root = Path(root).resolve()
    if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,99}', evaluation_id):
        raise ValueError('Invalid evaluation ID')
    history = root / 'docs/testing/performance/history'
    archives = root / 'artifacts/performance/archives'
    history.mkdir(parents=True, exist_ok=True)
    archives.mkdir(parents=True, exist_ok=True)
    record_path = history / (evaluation_id + '.json')
    archive_path = archives / (evaluation_id + '.zip')
    if record_path.exists() or archive_path.exists():
        raise FileExistsError('Evaluation IDs and archives are immutable; use a new ID')
    directory = Path(artifacts).resolve()
    allowed_root = root / 'artifacts/performance'
    if (not directory.is_dir() or not directory.is_relative_to(allowed_root)
            or directory == allowed_root or directory.is_relative_to(archives)):
        raise ValueError('Choose one evidence directory inside artifacts/performance, outside archives')
    files = []
    for path in sorted(directory.rglob('*')):
        if not path.is_file() or path.is_symlink() or not path.resolve().is_relative_to(directory):
            continue
        relative = path.relative_to(directory)
        # Dashboards are regenerable; keep raw evidence and standalone reports.
        # Never collect environments, runtime databases, source exports or models.
        if any(part in {'html', 'node_modules', '__pycache__'} for part in relative.parts):
            continue
        if path.suffix in RAW_SUFFIXES or path.name == 'report-zh.html':
            files.append(path)
    if not files:
        raise ValueError('No evaluation evidence found')
    baseline = load_json(directory/'baseline.json') if (directory/'baseline.json').exists() else {}
    accepted = {r['name'] for r in baseline.get('runs', [])}
    has_selection = isinstance(baseline.get('runs'), list)
    runs, incomplete, sources, starts = [], [], {}, []
    manifests = sorted(directory.rglob('manifest.json'))
    for manifest_path in manifests:
        if 'html' in manifest_path.relative_to(directory).parts:
            continue
        manifest = load_json(manifest_path)
        name = manifest_path.parent.relative_to(directory).as_posix()
        name = name if name != '.' else directory.name
        source = manifest.get('source')
        if source:
            sources[source.get('source_sha256') or name] = source
        if manifest.get('started_at_utc'):
            starts.append(manifest['started_at_utc'])
        summary_path = manifest_path.with_name('summary.json')
        if not summary_path.exists():
            incomplete.append(name)
            continue
        summary = load_json(summary_path)
        runs.append(dict(name=name, selected=(not has_selection or name in accepted),
                         workload=manifest.get('workload'),
                         source_sha256=(source or {}).get('source_sha256'),
                         questions_sha256=manifest.get('questions_sha256'),
                         comparability=manifest.get('comparability'),
                         requests=summary.get('requests'), successes=summary.get('successes'),
                         p95_ms=summary.get('client_e2e_all_requests_ms', {}).get('p95'),
                         successful_rps=summary.get('successful_rps'),
                         gate_failures=summary.get('gate_failures', [])))
    report_files = [Path(p).resolve() for p in reports]
    for path in report_files:
        if not path.is_file() or not path.is_relative_to(root/'docs'):
            raise ValueError('Reports must be saved repository documents')
    manifest_files = {p.relative_to(root).as_posix(): sha256(p) for p in files + report_files}
    record = dict(schema='javaqa-evaluation-history-v1', evaluation_id=evaluation_id,
                  label=label, kind=kind, outcome=outcome, access_policy=policy,
                  change=change, notes=notes, previous_id=previous_id,
                  recorded_at_utc=datetime.now(timezone.utc).isoformat(),
                  first_recorded_run_at_utc=min(starts) if starts else None,
                  artifact_directory=directory.relative_to(root).as_posix(),
                  source_revisions=list(sources.values()), runs=runs,
                  incomplete_runs=incomplete, exclusions=baseline.get('excluded', []),
                  accepted_requests=sum(r['requests'] or 0 for r in runs if r['selected']),
                  accepted_successes=sum(r['successes'] or 0 for r in runs if r['selected']),
                  reports=[p.relative_to(root).as_posix() for p in report_files],
                  file_hashes=manifest_files,
                  archive=dict(path=archive_path.relative_to(root).as_posix()))
    # Exclusive creation prevents accidental replacement. A failed archive is
    # retained as evidence of an interrupted registration, not silently reused.
    with zipfile.ZipFile(archive_path, 'x', compression=zipfile.ZIP_DEFLATED) as archive:
        for path in files + report_files:
            archive.write(path, path.relative_to(root).as_posix())
        archive.writestr('evaluation-record.json', json.dumps(record, ensure_ascii=False, indent=2))
    with zipfile.ZipFile(archive_path) as archive:
        for path in files + report_files:
            relative = path.relative_to(root).as_posix()
            expected = manifest_files[relative]
            if sha256(path) != expected or hashlib.sha256(archive.read(relative)).hexdigest() != expected:
                raise ValueError('Evidence changed during archiving; interrupted archive retained, use a new ID')
    record['archive']['sha256'] = sha256(archive_path)
    with record_path.open('x', encoding='utf-8') as stream:
        json.dump(record, stream, ensure_ascii=False, indent=2)
        stream.write('\n')
    rebuild_index(root)
    return record


def rebuild_index(root=ROOT):
    root = Path(root)
    history = root/'docs/testing/performance/history'
    records = [load_json(path) for path in history.glob('*.json')]
    records.sort(key=lambda r: (r.get('first_recorded_run_at_utc') or r['recorded_at_utc'], r['evaluation_id']))
    lines = ['# 优化与评测历史', '',
             '每个版本一份不可覆盖的 JSON 台账和独立证据 ZIP。新增结果追加新 ID，历史数据不覆盖；失败、负例、重试和中断如实保留。', '',
             '台账纳入版本管理；原始 JTL、日志、源码快照和报告归档留在本机 ignored 的 artifacts/performance/archives/。克隆仓库不会自动获得归档；迁移时须复制该目录并校验台账中的 SHA-256。', '',
             '以下是运行/策略版本记录，不是可以互相比提升百分比的统一排行榜；不同权限策略、模式、数据或计划分开解释。', '',
             '| 版本 | 说明 | 类型 / 结果 | 权限策略 | 选定请求/成功 | 证据 |',
             '| --- | --- | --- | --- | --- | --- |']
    for record in records:
        id = record['evaluation_id']
        label = record['label'].replace('|', '/')
        archive = record['archive']['path']
        lines.append(f'| [{id}](history/{id}.json) | {label} | {record["kind"]} / {record["outcome"]} | {record["access_policy"]} | {record["accepted_requests"]}/{record["accepted_successes"]} | [归档](../../../{archive}) |')
    lines += ['', '复现规则、登记命令和字段要求见 [记录规范](evaluation-recording.md)。历史缺失的原始日志只能注明缺失，不得重新跑一遍冒充原始结果。', '']
    (root/'docs/testing/performance/HISTORY.md').write_text('\n'.join(lines), encoding='utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--id', required=True)
    parser.add_argument('--label', required=True)
    parser.add_argument('--kind', required=True)
    parser.add_argument('--outcome', required=True)
    parser.add_argument('--policy', required=True)
    parser.add_argument('--change', required=True)
    parser.add_argument('--artifacts', type=Path, required=True)
    parser.add_argument('--report', type=Path, action='append', default=[])
    parser.add_argument('--notes', default='')
    parser.add_argument('--previous-id')
    args = parser.parse_args()
    record = register(evaluation_id=args.id, label=args.label, kind=args.kind,
                      outcome=args.outcome, policy=args.policy, change=args.change,
                      artifacts=args.artifacts, reports=args.report, notes=args.notes,
                      previous_id=args.previous_id)
    print(json.dumps(dict(evaluation_id=record['evaluation_id'], archive=record['archive'])))


if __name__ == '__main__':
    main()
