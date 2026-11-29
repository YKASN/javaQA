"""Maintain explicit local space grants and publish already-indexed Confluence snapshots."""
import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
for folder in ('data-pipeline',):
    sys.path.insert(0, str(ROOT/folder))
from pipeline.confluence.catalog import SourceCatalogClient, is_confluence


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--env-file', type=Path, help='Private backend/publisher environment, never committed')
    commands = parser.add_subparsers(dest='command', required=True)
    grants = commands.add_parser('grants'); grants.add_argument('--file', type=Path, required=True)
    sync = commands.add_parser('sync'); sync.add_argument('--documents-dir', type=Path, required=True)
    sync.add_argument('--indexes-ready', action='store_true', help='Assert these exact snapshots are fully indexed before activation')
    deactivate = commands.add_parser('deactivate'); deactivate.add_argument('--doc-id', action='append', required=True)
    args = parser.parse_args(argv)
    if args.env_file:
        from dotenv import load_dotenv
        load_dotenv(args.env_file, override=False)
    client = SourceCatalogClient()
    if args.command == 'grants':
        value = json.loads(args.file.read_text(encoding='utf-8-sig'))
        client.post('grants', value)
        print('Explicit space grants updated')
    elif args.command == 'deactivate':
        client.deactivate(args.doc_id); print('Source mappings deactivated')
    else:
        if not args.indexes_ready:
            parser.error('sync requires --indexes-ready; use ingestion publication for pending indexes')
        files = sorted(args.documents_dir.glob('*.json'))
        if not files:
            parser.error('No document snapshots found')
        published = 0
        for file in files:
            document = json.loads(file.read_text(encoding='utf-8'))
            if not is_confluence(document):
                continue
            metadata = document.get('metadata') or {}
            if document.get('active') is False or metadata.get('sync_status') in ('updating', 'partial', 'deleted', 'deleted_confirmed', 'not_visible', 'quarantined'):
                client.deactivate([document['doc_id']]); continue
            client.stage(document); published += 1
        client.commit(); print(f'Activated {published} indexed Confluence source mappings; no grants inferred')


if __name__ == '__main__':
    main()
