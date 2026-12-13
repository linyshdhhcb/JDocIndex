"""Opt-in compatibility patch for the exact Dify 1.9.1 service API controller."""
from hashlib import sha256
from pathlib import Path

target = Path("/app/api/controllers/service_api/dataset/hit_testing.py")
original = target.read_bytes()
anchor = b"        return self.perform_hit_testing(dataset, args)"
branch = b'''        if dataset.provider == "external":
            from flask import request
            from flask_login import current_user
            from werkzeug.exceptions import BadRequest, NotFound
            from services.hit_testing_service import HitTestingService

            if str(dataset.tenant_id) != str(tenant_id):
                raise NotFound()
            body = request.get_json()
            if set(body) - {"query", "external_retrieval_model"}:
                raise BadRequest("Only external retrieval settings are supported")
            settings = args.get("external_retrieval_model") or {}
            if set(settings) - {"top_k", "score_threshold", "score_threshold_enabled", "reranking_enable"}:
                raise BadRequest("Unsupported external retrieval setting")
            if settings.get("reranking_enable"):
                raise BadRequest("External reranking is unavailable")
            return HitTestingService.external_retrieve(
                dataset=dataset, query=args["query"], account=current_user,
                external_retrieval_model=settings, metadata_filtering_conditions=None,
            )

'''
clean = original.replace(branch + anchor, anchor)
if sha256(clean).hexdigest() != "b5b3dd9df0f3183165b7dac64c3fceb1eff1240c102102003d88b81ab6cc80cc":
    raise SystemExit("Refusing to modify an unknown Dify controller")
patched = clean.replace(anchor, branch + anchor)
if original != patched:
    compile(patched, str(target), "exec")
    stage = target.with_suffix(".tmp")
    stage.write_bytes(patched)
    stage.replace(target)
