from __future__ import annotations

import hashlib
import math
import re
import struct
from typing import Any

LOCAL_VECTOR_DIM = 256

# Maps common everyday synonyms to shared semantic roots so zero-download
# offline retrieval matches paraphrases (e.g. "power utility bill" -> "electricity invoice").
CONCEPT_GROUPS: dict[str, tuple[str, ...]] = {
    "concept_power": ("electricity", "electric", "power", "utility", "kwh", "watt", "energy", "grid"),
    "concept_bill": ("bill", "invoice", "receipt", "statement", "charge", "fee", "payment", "paid"),
    "concept_budget": ("budget", "cost", "price", "quote", "expense", "pricing", "spend", "estimate", "salary"),
    "concept_warranty": ("warranty", "guarantee", "coverage", "protection", "care", "service", "repair"),
    "concept_deadline": ("deadline", "due", "schedule", "timeline", "milestone", "by", "before", "target"),
    "concept_meeting": ("meeting", "call", "standup", "sync", "agenda", "minutes", "discussion", "session"),
    "concept_decision": ("decide", "decided", "decision", "agree", "agreed", "approved", "confirm", "confirmed", "conclude"),
    "concept_task": ("task", "todo", "action", "follow", "assign", "complete", "finish", "fix", "test", "ship"),
    "concept_doc": ("document", "pdf", "report", "paper", "notes", "summary", "spec", "contract", "form"),
    "concept_id": ("registration", "license", "serial", "account", "reference", "policy", "number", "code"),
    "concept_person": ("ask", "review", "owner", "manager", "team", "engineer", "client", "vendor"),
}

_SYNONYM_TO_CONCEPT: dict[str, str] = {
    word: concept
    for concept, words in CONCEPT_GROUPS.items()
    for word in words
}


def _normalize_token(tok: str) -> str:
    low = tok.lower()
    for suffix in ("ings", "ing", "tion", "ed", "es", "s"):
        if len(low) > 4 and low.endswith(suffix):
            return low[: -len(suffix)]
    return low


def _hash_feature(feature: str, dims: int = LOCAL_VECTOR_DIM) -> tuple[int, float]:
    digest = hashlib.blake2b(feature.encode("utf-8"), digest_size=8).digest()
    bucket = int.from_bytes(digest[:4], "little") % dims
    sign = 1.0 if (digest[4] & 1) == 0 else -1.0
    return bucket, sign


def embed_text_local(text: str, dims: int = LOCAL_VECTOR_DIM) -> list[float]:
    """Deterministic zero-dependency subword + concept vector embedding."""
    clean = (text or "").strip().lower()
    if not clean:
        return [0.0] * dims

    vec = [0.0] * dims
    tokens = re.findall(r"[a-z0-9]{2,24}", clean)
    if not tokens:
        return vec

    prev_norm = ""
    for raw in tokens[:1500]:
        norm = _normalize_token(raw)

        # Unigram
        b, s = _hash_feature(f"w:{norm}", dims)
        vec[b] += s * 1.2

        # Semantic concept bridge (synonym expansion)
        concept = _SYNONYM_TO_CONCEPT.get(raw) or _SYNONYM_TO_CONCEPT.get(norm)
        if concept:
            cb, cs = _hash_feature(f"c:{concept}", dims)
            vec[cb] += cs * 1.8

        # Bigram
        if prev_norm:
            bb, bs = _hash_feature(f"b:{prev_norm}_{norm}", dims)
            vec[bb] += bs * 0.75
        prev_norm = norm

        # Character 3-grams for partial/morphological recall
        if len(raw) >= 4:
            padded = f"^{raw}$"
            for i in range(len(padded) - 2):
                tri = padded[i : i + 3]
                tb, ts = _hash_feature(f"g:{tri}", dims)
                vec[tb] += ts * 0.35

    norm_sq = sum(v * v for v in vec)
    if norm_sq <= 0.0:
        return vec
    inv = 1.0 / math.sqrt(norm_sq)
    return [v * inv for v in vec]


def pack_vector(vec: list[float]) -> bytes:
    if not vec:
        return b""
    return struct.pack(f"<{len(vec)}f", *vec)


def unpack_vector(blob: bytes) -> list[float]:
    if not blob or len(blob) % 4 != 0:
        return []
    count = len(blob) // 4
    return list(struct.unpack(f"<{count}f", blob))


def cosine_similarity(a: list[float], b: list[float]) -> float:
    if not a or not b or len(a) != len(b):
        return 0.0
    dot = sum(x * y for x, y in zip(a, b))
    return max(-1.0, min(1.0, dot))


def reciprocal_rank_fusion(
    lexical_ids: list[int],
    semantic_ranked: list[tuple[int, float]],
    *,
    k: int = 35,
) -> dict[int, dict[str, Any]]:
    """Fuse lexical (FTS5) rank and dense cosine rank cleanly into hybrid relevance scores."""
    lex_ranks = {item_id: idx + 1 for idx, item_id in enumerate(lexical_ids)}
    sem_ranks = {item_id: idx + 1 for idx, (item_id, _sim) in enumerate(semantic_ranked)}
    sem_sims = {item_id: sim for item_id, sim in semantic_ranked}

    all_ids = set(lex_ranks.keys()) | set(sem_ranks.keys())
    fused: dict[int, dict[str, Any]] = {}
    for item_id in all_ids:
        score = 0.0
        in_lex = item_id in lex_ranks
        in_sem = item_id in sem_ranks
        if in_lex:
            score += 1.0 / (k + lex_ranks[item_id])
        if in_sem:
            score += 1.0 / (k + sem_ranks[item_id]) + max(0.0, sem_sims[item_id]) * 0.015

        if in_lex and in_sem:
            mode = "hybrid"
        elif in_lex:
            mode = "lexical"
        else:
            mode = "semantic"

        fused[item_id] = {
            "rrf_score": round(score, 5),
            "semantic_score": round(sem_sims.get(item_id, 0.0), 3),
            "match_mode": mode,
        }
    return fused
