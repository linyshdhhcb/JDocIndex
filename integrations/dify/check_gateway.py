"""Run in the Dify API Python environment against the isolated RagConsumer fixture."""

import os
from urllib.parse import urlsplit

from services.knowledge.entities.external import ExternalRetrievalConfig, ExternalKnowledgeRetrievalRequest
from services.knowledge.external.adapters import ExternalKnowledgeGateway


def main():
    endpoint = os.environ["JDOCINDEX_DIFY_ENDPOINT"]
    token = os.environ["DIFY_KEY"]
    url = urlsplit(endpoint)
    if (url.scheme != "https" or not url.hostname or url.username is not None or url.query
            or url.fragment or len(token) < 32):
        raise ValueError("Set the authorized HTTPS fixture URL and a dedicated DIFY_KEY")
    gateway = ExternalKnowledgeGateway()
    gateway.check_settings({"endpoint": endpoint, "api_key": token})
    hits = gateway.retrieve(ExternalKnowledgeRetrievalRequest(
        endpoint=endpoint, api_key=token, knowledge_id="manual", query="bar",
        retrieval_model=ExternalRetrievalConfig(top_k=1, score_threshold=0.5, score_threshold_enabled=True),
        metadata_filters=None,
    ))
    if len(hits) != 1 or "001.50 bar" not in hits[0].content or hits[0].title != "example.txt":
        raise RuntimeError("Unexpected Dify result")
    if hits[0].score is None or not 0.5 <= hits[0].score <= 1 or (hits[0].metadata or {}).get("revision") != 1:
        raise RuntimeError("Unexpected score or revision")
    print("Dify gateway accepted registration, text, title, score and source revision")


if __name__ == "__main__":
    main()
