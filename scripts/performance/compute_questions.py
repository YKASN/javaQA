"""Freeze 120 English strings from 12 private seed questions without a model API."""
import argparse
import hashlib
import json
from pathlib import Path

TEMPLATES=(
    '{query}',
    'Please answer this question from the company documentation: {query}',
    'I need clarification on the following: {query}',
    'Could you help me understand this question? {query}',
    'According to the available documents, {query}',
    'Please explain the documented guidance on this: {query}',
    'For an employee using the documented process, {query}',
    'I am checking the internal guidance: {query}',
    'Please use the knowledge base to explain this: {query}',
    'For my current work, I need to know: {query}',
)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--seeds',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--manifest',type=Path,required=True)
    args=parser.parse_args()
    seeds=args.seeds.read_text(encoding='utf-8').splitlines();assert len(seeds)==12 and len(set(seeds))==12
    questions=[template.format(query=query) for template in TEMPLATES for query in seeds]
    assert len(set(questions))==120
    args.output.parent.mkdir(parents=True,exist_ok=True)
    with args.output.open('x',encoding='utf-8',newline='\n') as stream:stream.write('\n'.join(questions)+'\n')
    value=dict(schema='javaqa-compute-questions-v1',strings=120,seed_topics=12,templates=list(TEMPLATES),
        scope='120 distinct strings over 12 seed topics; NOT 120 independent knowledge topics or quality acceptance',
        seeds_sha256=hashlib.sha256(args.seeds.read_bytes()).hexdigest(),questions_sha256=hashlib.sha256(args.output.read_bytes()).hexdigest(),
        requires_real_authorized_topk_preflight=True,external_model_calls=0)
    with args.manifest.open('x',encoding='utf-8') as stream:json.dump(value,stream,indent=2)
    print(json.dumps(value))


if __name__=='__main__':main()
