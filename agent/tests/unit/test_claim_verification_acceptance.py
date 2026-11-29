"""Safety and metric contracts for offline MiniCheck validation."""
import hashlib
import json
import sqlite3
from types import SimpleNamespace

import pytest

from eval.claim_verification_acceptance import check_acl_denial, load_cases, prepare_reviewed_case, summarize, verify_sources

pytestmark = pytest.mark.no_storage


def test_false_accepts_are_not_hidden_by_supported_accuracy():
    rows = [
        {"case_id":"correct", "expected_verdict":"supported", "verdict":"supported"},
        {"case_id":"invented-year", "expected_verdict":"insufficient_evidence", "verdict":"supported"},
        {"case_id":"reversed-status", "expected_verdict":"contradicted", "verdict":"not_supported"},
    ]
    report = summarize(rows)
    assert report["false_accepts"] == 1 and report["unsupported_cases"] == 2
    assert report["false_accept_ids"] == ["invented-year"]
    assert report["false_accept_rate"] == 0.5 and report["false_rejects"] == 0


def test_unverified_results_are_not_counted_as_supported():
    report = summarize([{"case_id":"timeout", "expected_verdict":"supported", "verdict":"needs_review"}])
    assert report["needs_review"] == 1 and report["verified"] == 0
    assert report["false_rejects"] == 1
    assert report["false_accept_rate"] is None


def test_holdout_cannot_reuse_development_document(tmp_path):
    cases = [{"case_id":str(i), "split":split, "expected_verdict":"supported", "review_reason":"Checked original",
              "evidence":[{"doc_id":"same-source"}]} for i, split in enumerate(["dev", "holdout"])]
    path = tmp_path/"cases.json"
    raw = json.dumps({"reviewer":"Codex", "frozen_before_inference":True, "cases":cases}).encode()
    path.write_bytes(raw)
    with pytest.raises(ValueError, match="holdout_documents_overlap"):
        load_cases(path, hashlib.sha256(raw).hexdigest())


def test_changed_frozen_labels_are_rejected(tmp_path):
    path = tmp_path/"cases.json"
    path.write_text('{"cases":[]}', encoding="utf-8")
    with pytest.raises(ValueError, match="frozen_dataset_changed"):
        load_cases(path, "0"*64)


@pytest.mark.parametrize("language", ["zh", None])
def test_non_english_or_undeclared_cases_require_explicit_opt_in(tmp_path, language):
    case = {"case_id":"language-probe", "split":"regression", "expected_verdict":"supported",
            "review_reason":"Explicit language capability fixture.", "evidence":[{"doc_id":"doc"}],
            "claim_language":language, "source_language":"en"}
    path = tmp_path/"cases.json"
    raw = json.dumps({"reviewer":"Codex", "frozen_before_inference":True, "cases":[case]}).encode()
    path.write_bytes(raw)
    digest = hashlib.sha256(raw).hexdigest()
    with pytest.raises(ValueError, match="english_cases_required"):
        load_cases(path, digest)
    assert load_cases(path, digest, allow_non_english=True)["cases"] == [case]


@pytest.mark.parametrize("allowed", [[], ["doc"]])
def test_acl_negative_is_read_only_and_requires_a_denied_fixture(tmp_path, allowed):
    calls=[]
    authority=SimpleNamespace(access=lambda actor, ids:(calls.append((actor,ids)) or {"allowed_doc_ids":allowed}))
    permissions=SimpleNamespace(authority=authority,source_provider=SimpleNamespace(_load=lambda id:{'doc_id':id}))
    if allowed:
        with pytest.raises(ValueError,match='acl_negative_not_denied'):
            check_acl_denial(permissions,'actor','doc',tmp_path)
    else:
        assert check_acl_denial(permissions,'actor','doc',tmp_path)['live_database_modified'] is False
    assert calls==[('actor',['doc'])]


@pytest.mark.parametrize("change,error", [("body", "frozen_source_changed"), ("quote", "original_excerpt_changed"), ("denied", "source_access_denied")])
def test_current_authority_hash_and_original_fragment_must_match(tmp_path, change, error):
    path = tmp_path/"doc.json"
    raw = json.dumps({"doc_id":"doc", "content":"Source passage"}).encode()
    path.write_bytes(raw)
    evidence = {"doc_id":"doc", "document_file_sha256":hashlib.sha256(raw).hexdigest(),
                "quote":"Source passage", "source_start":0, "source_end":14}
    if change == "body":
        path.write_text(json.dumps({"doc_id":"doc", "content":"Changed passage"}))
    if change == "quote":
        evidence["quote"] = "Fabricated passage"
    permissions = SimpleNamespace(get_accessible_doc_ids_strict=lambda *args, **kwargs: [] if change == "denied" else ["doc"])
    with pytest.raises(ValueError, match=error):
        verify_sources([{"evidence":[evidence]}], tmp_path, permissions, "actor")


@pytest.mark.parametrize("missing_version", [False, True])
def test_reviewed_context_adapter_preserves_later_anchor_and_does_not_invent_lineage(tmp_path, missing_version):
    body = "# Older scope\n\nApproved.\n\n# Current scope\n\nApproved."
    document = {"doc_id":"policy", "content":body, "metadata":{} if missing_version else {"version":7}}
    raw = json.dumps(document).encode()
    (tmp_path/"policy.json").write_bytes(raw)
    case = {"case_id":"reviewed-case", "claim":"The current scope is approved.", "evidence":[{
        "doc_id":"policy", "document_file_sha256":hashlib.sha256(raw).hexdigest(),
        "quote":"Approved.", "source_start":body.rindex("Approved."), "source_end":len(body),
    }]}
    prepared = prepare_reviewed_case(case, tmp_path)
    if missing_version:
        assert prepared.reason == "source_lineage_missing" and not prepared.premise
    else:
        assert prepared.status == "ready" and "# Current scope" in prepared.premise
        assert "# Older scope" not in prepared.premise
        assert prepared.sources[0].anchors[0].start == body.rindex("Approved.")
        assert prepared.sources[0].provenance["source_version"] == "7"


def test_reviewed_context_adapter_rejects_changed_frozen_body_before_constructing_context(tmp_path):
    (tmp_path/"policy.json").write_text(json.dumps({"doc_id":"policy", "content":"Changed policy."}))
    with pytest.raises(ValueError, match="frozen_source_changed"):
        prepare_reviewed_case({"case_id":"changed", "claim":"A claim.", "evidence":[{
            "doc_id":"policy", "document_file_sha256":"0"*64,
            "quote":"policy", "source_start":0,"source_end":6,
        }]}, tmp_path)
