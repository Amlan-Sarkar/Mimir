from __future__ import annotations

import json
import re
from collections import Counter
from typing import Any

import httpx


DEADLINE_PATTERN = re.compile(
    r"\b(?:by|before|on|due|until|till)\s+("
    r"today|tomorrow|tonight|this\s+(?:week|weekend|evening|friday|monday|tuesday|wednesday|thursday|saturday|sunday)|"
    r"next\s+(?:week|month|monday|tuesday|wednesday|thursday|friday|saturday|sunday)|"
    r"monday|tuesday|wednesday|thursday|friday|saturday|sunday|"
    r"eod|eow|\d{1,2}[/-]\d{1,2}(?:[/-]\d{2,4})?|"
    r"(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\s+\d{1,2}"
    r")\b",
    re.IGNORECASE,
)

TASK_LEAD_PATTERN = re.compile(
    r"^(?:(?:first|then|next|also|finally|please)[,:]?|"
    r"remember\s+to|make\s+sure\s+to|don't\s+forget\s+to|"
    r"i\s+(?:need\s+to|should(?:\s+also)?|must|have\s+to|will|want\s+to|gotta)|"
    r"we\s+(?:need\s+to|should|must|have\s+to|will)|"
    r"todo:?|action:?|task:?)\s+",
    re.IGNORECASE,
)

ACTION_VERBS = {
    "fix", "test", "finish", "complete", "build", "create", "review", "ask", "send", "email",
    "call", "check", "update", "deploy", "ship", "write", "prepare", "schedule", "verify",
    "install", "design", "refactor", "submit", "buy", "book", "clean", "add", "remove", "resolve",
}

DECISION_CUES = (
    "decided", "agreed", "confirmed", "approved", "finalized", "settled on", "will use",
    "chosen", "going with", "we will", "conclusion", "resolved to",
)

STOP_WORDS = {
    "about", "above", "after", "again", "against", "because", "before", "being", "below",
    "between", "could", "doing", "during", "first", "found", "great", "having", "however",
    "important", "might", "other", "really", "should", "since", "something", "their", "there",
    "these", "thing", "think", "those", "through", "today", "tomorrow", "under", "until",
    "using", "where", "which", "while", "would", "sunday", "monday", "tuesday", "wednesday",
    "thursday", "friday", "saturday", "finish", "design", "review",
}

CAPITALIZED_SKIP = {
    "First", "Then", "Next", "Also", "Finally", "Please", "Today", "Tomorrow", "Sunday",
    "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "January", "February",
    "March", "April", "May", "June", "July", "August", "September", "October", "November",
    "December", "The", "This", "That", "There", "Here", "When", "Where", "What", "Note",
    "Action", "Topic", "Summary", "Android", "Windows", "Linux", "Python", "FastAPI",
}


def split_sentences(text: str) -> list[str]:
    normalized = re.sub(r"\r\n?", "\n", text.strip())
    if not normalized:
        return []
    raw_lines = [ln.strip() for ln in normalized.splitlines() if ln.strip()]
    sentences: list[str] = []
    for line in raw_lines:
        stripped = re.sub(r"^[-*•\d.)]+\s+", "", line).strip()
        parts = re.split(r"(?<=[.!?])\s+", stripped)
        for part in parts:
            p = part.strip()
            if len(p) >= 3:
                sentences.append(p)
    return sentences


def detect_domain(text: str, input_kind: str) -> str:
    low = text.lower()
    if any(w in low for w in ("meeting", "agenda", "minutes", "stakeholder", "sprint", "standup", "decision")):
        return "Meeting"
    if any(w in low for w in ("lecture", "chapter", "theorem", "definition", "exam", "syllabus", "professor")):
        return "Lecture"
    if any(w in low for w in ("abstract", "methodology", "hypothesis", "experiment", "limitation", "dataset", "citation")):
        return "Research"
    if any(w in low for w in ("step 1", "step-by-step", "tutorial", "install", "how to", "command")):
        return "Tutorial"
    if any(w in low for w in ("brainstorm", "idea", "what if", "opportunity", "roadmap", "concept")):
        return "Brainstorm"
    if any(w in low for w in ("revenue", "budget", "invoice", "quarterly", "kpi", "proposal", "contract")):
        return "Business Document"
    if input_kind == "conversation":
        return "Discussion"
    if input_kind == "voice":
        return "Personal Note"
    return "General"


def _extract_entities(text: str) -> dict[str, list[str]]:
    people: list[str] = []
    for match in re.finditer(r"\b(?:ask|email|call|message|tell|with|from|assign(?:ed)?\s+to)\s+([A-Z][a-z]{2,20})\b", text):
        cand = match.group(1)
        if cand not in CAPITALIZED_SKIP and cand not in people:
            people.append(cand)
    for match in re.finditer(r"\b([A-Z][a-z]{2,18})\s+(?:said|noted|agreed|confirmed|mentioned|reviewed)\b", text):
        cand = match.group(1)
        if cand not in CAPITALIZED_SKIP and cand not in people:
            people.append(cand)

    dates: list[str] = []
    for m in DEADLINE_PATTERN.finditer(text):
        d = m.group(1).strip()
        if d not in dates:
            dates.append(d)
    for day in re.findall(r"\b(?:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|Tomorrow|Today)\b", text, re.IGNORECASE):
        cap = day.capitalize()
        if cap not in dates:
            dates.append(cap)

    figures: list[str] = []
    for fig in re.findall(r"(?:[$₹€£]\s?\d[\d,]*(?:\.\d+)?|\b\d+(?:\.\d+)?%)", text):
        f = fig.strip()
        if f not in figures:
            figures.append(f)

    urls: list[str] = []
    for u in re.findall(r"https?://[^\s)>]+", text):
        if u not in urls:
            urls.append(u)

    return {
        "people": people[:8],
        "dates": dates[:8],
        "figures": figures[:8],
        "links": urls[:6],
    }


def _extract_topics(text: str, domain: str) -> list[str]:
    words = re.findall(r"\b[A-Za-z][A-Za-z0-9_-]{3,22}\b", text)
    counts = Counter()
    display_map: dict[str, str] = {}
    for w in words:
        lw = w.lower()
        if lw in STOP_WORDS or lw in ACTION_VERBS:
            continue
        score = 2 if w[0].isupper() else 1
        counts[lw] += score
        display_map.setdefault(lw, w)

    topics = [display_map[k] for k, _ in counts.most_common(5)]
    if domain != "General" and domain not in topics:
        topics.append(domain)
    return topics[:6]


def _extract_task_from_sentence(sentence: str) -> dict[str, str] | None:
    clean = sentence.rstrip(".!").strip()
    if not clean or clean.endswith("?"):
        return None

    due_match = DEADLINE_PATTERN.search(clean)
    due_label = due_match.group(1).strip().capitalize() if due_match else ""

    matched_lead = TASK_LEAD_PATTERN.match(clean)
    candidate = clean[matched_lead.end():].strip() if matched_lead else clean

    # Check if starts with an action verb (e.g., "Fix the download queue")
    first_word = candidate.split(" ", 1)[0].lower().strip(",:")
    has_task_intent = bool(matched_lead) or (first_word in ACTION_VERBS) or bool(due_label)
    if not has_task_intent or len(candidate) < 4:
        return None

    # Remove trailing deadline phrase when turning into crisp task title if leading verb exists
    task_title = candidate[0].upper() + candidate[1:]
    if due_match:
        low_clean = clean.lower()
        if any(p in low_clean for p in ("urgent", "asap", "critical", "immediately", "first", "must", "by ")):
            priority = "high"
        else:
            priority = "medium"
    elif any(w in clean.lower() for w in ("urgent", "critical", "asap", "must", "first")):
        priority = "high"
    else:
        priority = "medium"

    return {
        "title": task_title[:160],
        "priority": priority,
        "due_label": due_label,
        "source_quote": sentence[:240],
    }


def quick_live_preview(transcript: str) -> dict[str, Any]:
    """Fast real-time extraction for live microphone feedback while recording."""
    sentences = split_sentences(transcript)
    tasks = []
    seen = set()
    for s in sentences:
        t = _extract_task_from_sentence(s)
        if t and t["title"].lower() not in seen:
            seen.add(t["title"].lower())
            tasks.append(t)
    entities = _extract_entities(transcript)
    return {
        "word_count": len(transcript.split()),
        "tasks": tasks[:8],
        "entities": entities,
        "questions": [s for s in sentences if s.endswith("?")][:5],
    }


def analyze_text_offline(
    *,
    text: str,
    title_hint: str = "",
    input_kind: str = "text",
    output_mode: str = "auto",
) -> dict[str, Any]:
    """Structured local-first understanding engine (works zero-cost with no external API key)."""
    sentences = split_sentences(text)
    domain = detect_domain(text, input_kind)
    topics = _extract_topics(text, domain)
    entities = _extract_entities(text)

    tasks: list[dict[str, str]] = []
    seen_tasks: set[str] = set()
    decisions: list[str] = []
    questions: list[str] = []
    highlights: list[str] = []

    for s in sentences:
        low = s.lower()
        if s.endswith("?") or any(k in low for k in ("open question", "unclear", "tbd", "need clarity")):
            questions.append(s)

        if any(cue in low for cue in DECISION_CUES):
            decisions.append(s)

        task = _extract_task_from_sentence(s)
        if task and task["title"].lower() not in seen_tasks:
            seen_tasks.add(task["title"].lower())
            tasks.append(task)

    # Score highlights based on numbers, entity hits, decision/task relevance, and position
    scored: list[tuple[int, int, str]] = []
    for idx, s in enumerate(sentences):
        sc = 0
        if idx == 0:
            sc += 2
        if any(ch.isdigit() for ch in s):
            sc += 2
        if any(d in s.lower() for d in DECISION_CUES):
            sc += 3
        if any(p in s for p in entities["people"]):
            sc += 2
        if 20 <= len(s) <= 220:
            sc += 1
        scored.append((sc, -idx, s))

    scored.sort(reverse=True)
    for _, _, s in scored[:6]:
        if s not in highlights:
            highlights.append(s)

    if output_mode == "quick_summary":
        summary_parts = highlights[:2] if highlights else sentences[:2]
    else:
        summary_parts = highlights[:3] if highlights else sentences[:3]

    summary = " ".join(summary_parts).strip()
    if not summary:
        summary = text.strip()[:280] or "Saved item ready for review."

    # Build adaptive insights & domain-aware extras
    insights: list[str] = []
    if tasks:
        dated = [t for t in tasks if t["due_label"]]
        if dated:
            insights.append(f"{len(tasks)} action item(s) identified, with deadline cue: {dated[0]['due_label']}.")
        else:
            insights.append(f"{len(tasks)} concrete action item(s) extracted for follow-up.")
    if decisions:
        insights.append(f"{len(decisions)} decision/agreement statement(s) captured.")
    if questions:
        insights.append(f"{len(questions)} unresolved question(s) flagged for follow-up.")
    if entities["people"]:
        insights.append("Key people referenced: " + ", ".join(entities["people"]) + ".")
    if not insights and topics:
        insights.append(f"Primary focus areas detected: {', '.join(topics[:4])}.")

    adaptive_items: list[dict[str, str]] = []
    if domain == "Lecture" or output_mode == "study_flashcards":
        for idx, h in enumerate(highlights[:4], start=1):
            adaptive_items.append({
                "label": f"Study Card {idx}",
                "detail": h,
            })
    elif domain == "Tutorial":
        for idx, s in enumerate(sentences[:6], start=1):
            adaptive_items.append({
                "label": f"Step {idx}",
                "detail": s,
            })

    resolved_title = title_hint.strip()
    if not resolved_title or resolved_title.lower() in {"untitled", "voice session", "new note"}:
        if topics:
            lead_topic = topics[0]
            resolved_title = f"{lead_topic} · {domain}" if domain != "General" else f"{lead_topic} Notes"
        elif sentences:
            resolved_title = sentences[0][:56].rstrip(".,!?")
        else:
            resolved_title = "Captured Knowledge"

    tags = [t.lower().replace(" ", "-") for t in topics[:5]]
    return {
        "title": resolved_title[:100],
        "detected_domain": domain,
        "summary": summary,
        "highlights": highlights,
        "decisions": decisions,
        "questions": questions,
        "insights": insights,
        "entities": entities,
        "topics": topics,
        "adaptive_items": adaptive_items,
        "tasks": tasks,
        "tags": tags,
        "provider_used": "offline-heuristic",
    }


async def _transcribe_audio_cloud(
    *,
    provider: str,
    api_key: str,
    model_name: str,
    audio_base64: str,
    audio_mime: str,
    filename: str,
) -> str:
    if provider == "gemini":
        model = model_name or "gemini-2.5-flash"
        url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={api_key}"
        payload = {
            "contents": [
                {
                    "parts": [
                        {"text": "Transcribe this audio accurately into plain English text preserving speakers, names, numbers, dates, and action items."},
                        {"inline_data": {"mime_type": audio_mime, "data": audio_base64}},
                    ]
                }
            ]
        }
        async with httpx.AsyncClient(timeout=60.0) as client:
            r = await client.post(url, json=payload)
            r.raise_for_status()
            return r.json()["candidates"][0]["content"]["parts"][0]["text"].strip()

    if provider == "openai":
        import base64 as _b64

        raw_bytes = _b64.b64decode(audio_base64)
        async with httpx.AsyncClient(timeout=60.0) as client:
            r = await client.post(
                "https://api.openai.com/v1/audio/transcriptions",
                headers={"Authorization": f"Bearer {api_key}"},
                data={"model": "whisper-1"},
                files={"file": (filename or "audio.wav", raw_bytes, audio_mime)},
            )
            r.raise_for_status()
            return str(r.json().get("text", "")).strip()

    return ""


async def analyze_with_hybrid_ai(
    *,
    text: str,
    title_hint: str,
    input_kind: str,
    output_mode: str,
    settings: dict[str, str],
    image_base64: str | None = None,
    image_mime: str | None = None,
    audio_base64: str | None = None,
    audio_mime: str | None = None,
    source_filename: str = "",
) -> dict[str, Any]:
    """Use configured Gemini / OpenAI / Ollama backend when available, falling back cleanly offline."""
    provider = (settings.get("ai_provider") or "offline").strip().lower()
    api_key = (settings.get("api_key") or "").strip()
    model_name = (settings.get("model_name") or "").strip()
    ollama_url = (settings.get("ollama_url") or "http://localhost:11434").strip().rstrip("/")

    effective_text = text
    if (
        input_kind == "audio"
        and audio_base64
        and audio_mime
        and provider in {"gemini", "openai"}
        and api_key
        and text.startswith("Audio file ")
    ):
        try:
            cloud_transcript = await _transcribe_audio_cloud(
                provider=provider,
                api_key=api_key,
                model_name=model_name,
                audio_base64=audio_base64,
                audio_mime=audio_mime,
                filename=source_filename or "audio.wav",
            )
            if cloud_transcript:
                effective_text = cloud_transcript
        except Exception:
            pass

    if provider == "offline" or (provider in {"gemini", "openai"} and not api_key):
        offline_res = analyze_text_offline(
            text=effective_text,
            title_hint=title_hint,
            input_kind=input_kind,
            output_mode=output_mode,
        )
        offline_res["resolved_text"] = effective_text
        return offline_res

    prompt = (
        "You are Mimir, an intelligent understanding engine. "
        "Analyze the user's input deeply—understand context, extract what matters, separate facts/decisions/tasks/questions, "
        "and return STRICT JSON only with keys: "
        '{"title": str, "detected_domain": str, "summary": str, "highlights": [str], '
        '"decisions": [str], "questions": [str], "insights": [str], '
        '"entities": {"people":[str],"dates":[str],"figures":[str],"links":[str]}, '
        '"topics": [str], "adaptive_items": [{"label":str,"detail":str}], '
        '"tasks": [{"title":str,"priority":"high|medium|low","due_label":str,"source_quote":str}], '
        '"tags": [str]}.\n'
        f"Requested Output Style: {output_mode}. Input Type: {input_kind}. Title Hint: {title_hint or 'auto'}.\n"
        f"CONTENT:\n{effective_text[:18000]}"
    )

    try:
        raw_json_str = ""
        used_label = provider
        if provider == "gemini":
            model = model_name or "gemini-2.5-flash"
            used_label = f"gemini:{model}"
            parts: list[dict[str, Any]] = [{"text": prompt}]
            if image_base64 and image_mime:
                parts.append({"inline_data": {"mime_type": image_mime, "data": image_base64}})
            url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={api_key}"
            async with httpx.AsyncClient(timeout=30.0) as client:
                r = await client.post(
                    url,
                    json={
                        "contents": [{"parts": parts}],
                        "generationConfig": {"responseMimeType": "application/json"},
                    },
                )
                r.raise_for_status()
                raw_json_str = r.json()["candidates"][0]["content"]["parts"][0]["text"]

        elif provider == "openai":
            model = model_name or "gpt-4o-mini"
            used_label = f"openai:{model}"
            user_content: Any
            if image_base64 and image_mime:
                user_content = [
                    {"type": "text", "text": prompt},
                    {"type": "image_url", "image_url": {"url": f"data:{image_mime};base64,{image_base64}"}},
                ]
            else:
                user_content = prompt
            async with httpx.AsyncClient(timeout=30.0) as client:
                r = await client.post(
                    "https://api.openai.com/v1/chat/completions",
                    headers={"Authorization": f"Bearer {api_key}"},
                    json={
                        "model": model,
                        "response_format": {"type": "json_object"},
                        "messages": [{"role": "user", "content": user_content}],
                    },
                )
                r.raise_for_status()
                raw_json_str = r.json()["choices"][0]["message"]["content"]

        elif provider == "ollama":
            model = model_name or "llama3.2"
            used_label = f"ollama:{model}"
            async with httpx.AsyncClient(timeout=45.0) as client:
                r = await client.post(
                    f"{ollama_url}/api/generate",
                    json={"model": model, "prompt": prompt, "format": "json", "stream": False},
                )
                r.raise_for_status()
                raw_json_str = r.json().get("response", "")

        parsed = _extract_json_block(raw_json_str)
        if parsed and isinstance(parsed, dict) and parsed.get("summary"):
            normalized = _normalize_ai_payload(parsed, title_hint, used_label)
            normalized["resolved_text"] = effective_text
            return normalized
    except Exception:
        pass

    fallback = analyze_text_offline(
        text=effective_text,
        title_hint=title_hint,
        input_kind=input_kind,
        output_mode=output_mode,
    )
    fallback["provider_used"] = "offline-heuristic (AI fallback)"
    fallback["resolved_text"] = effective_text
    return fallback


async def ask_knowledge(
    *,
    question: str,
    items: list[dict[str, Any]],
    tasks: list[dict[str, Any]],
    settings: dict[str, str],
) -> dict[str, Any]:
    """Cross-document Ask AI powered by hybrid lexical + semantic ranking, conflict detection & verified citations."""
    from backend.embeddings import cosine_similarity, embed_text_local, reciprocal_rank_fusion

    q_tokens = {
        tok.lower()
        for tok in re.findall(r"\b[A-Za-z0-9]{2,20}\b", question)
        if tok.lower() not in {"what", "where", "when", "which", "about", "this", "that", "have", "with", "from", "show", "give", "were", "made", "still"}
    }

    # If items came straight from database.list_items(query=question), preserve RRF ranking;
    # otherwise compute local hybrid lexical + semantic scores here.
    lex_scored: list[tuple[int, int]] = []
    sem_scored: list[tuple[int, float]] = []
    q_vec = embed_text_local(question)
    item_by_id: dict[int, dict[str, Any]] = {}

    for item in items:
        iid = int(item["id"])
        item_by_id[iid] = item
        haystack = " ".join([
            item.get("title", ""),
            item.get("summary", ""),
            item.get("extracted_text", ""),
            item.get("user_notes", ""),
            " ".join(item.get("tags", [])),
        ]).lower()
        overlap = sum(1 for tok in q_tokens if tok in haystack)
        if overlap > 0:
            lex_scored.append((iid, overlap))
        sim = float(item.get("semantic_score") or 0.0)
        if sim <= 0.0:
            sim = cosine_similarity(q_vec, embed_text_local(haystack[:6000]))
        if sim >= 0.14:
            sem_scored.append((iid, sim))

    lex_scored.sort(key=lambda pair: pair[1], reverse=True)
    sem_scored.sort(key=lambda pair: pair[1], reverse=True)
    fused = reciprocal_rank_fusion([iid for iid, _ in lex_scored], sem_scored)

    if fused:
        ranked_ids = sorted(
            fused.keys(),
            key=lambda iid: (fused[iid]["rrf_score"], item_by_id[iid].get("updated_at", 0)),
            reverse=True,
        )
        relevant = [item_by_id[iid] for iid in ranked_ids[:6]]
    else:
        relevant = sorted(items, key=lambda it: it.get("updated_at", 0), reverse=True)[:5]

    citations = [
        {
            "item_id": it["id"],
            "title": it["title"],
            "domain": it.get("detected_domain", "General"),
            "match_mode": (fused.get(int(it["id"]), {}).get("match_mode") or it.get("match_mode") or "context"),
            "excerpt": (it.get("summary") or it.get("extracted_text", ""))[:180],
        }
        for it in relevant
    ]

    # Try external/local LLM when configured
    provider = (settings.get("ai_provider") or "offline").strip().lower()
    api_key = (settings.get("api_key") or "").strip()
    model_name = (settings.get("model_name") or "").strip()
    ollama_url = (settings.get("ollama_url") or "http://localhost:11434").strip().rstrip("/")

    if provider != "offline" and (provider == "ollama" or api_key):
        context_block = "\n\n".join(
            f"[Source #{it['id']}: {it['title']} ({it.get('detected_domain', 'General')})]\n"
            f"Summary: {it.get('summary', '')}\n"
            f"Decisions: {it.get('structured', {}).get('decisions', [])}\n"
            f"Highlights: {it.get('structured', {}).get('highlights', [])}\n"
            f"Excerpt: {it.get('extracted_text', '')[:1200]}"
            for it in relevant
        )
        pending_list = [f"- {t['title']} (due: {t.get('due_label') or 'none'}, source #{t.get('item_id')})" for t in tasks if t["status"] == "pending"][:15]
        prompt = (
            "You are Mimir Ask AI answering purely from the user's saved knowledge library. "
            "Always cite source titles/IDs cleanly, call out any conflicting statements or unanswered questions without inventing answers, "
            "and highlight pending tasks when relevant.\n\n"
            f"QUESTION: {question}\n\nSAVED KNOWLEDGE:\n{context_block}\n\nPENDING TASKS:\n" + "\n".join(pending_list)
        )
        try:
            answer = ""
            if provider == "gemini":
                model = model_name or "gemini-2.5-flash"
                r_url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={api_key}"
                async with httpx.AsyncClient(timeout=30.0) as client:
                    r = await client.post(r_url, json={"contents": [{"parts": [{"text": prompt}]}]})
                    r.raise_for_status()
                    answer = r.json()["candidates"][0]["content"]["parts"][0]["text"]
            elif provider == "openai":
                model = model_name or "gpt-4o-mini"
                async with httpx.AsyncClient(timeout=30.0) as client:
                    r = await client.post(
                        "https://api.openai.com/v1/chat/completions",
                        headers={"Authorization": f"Bearer {api_key}"},
                        json={"model": model, "messages": [{"role": "user", "content": prompt}]},
                    )
                    r.raise_for_status()
                    answer = r.json()["choices"][0]["message"]["content"]
            elif provider == "ollama":
                model = model_name or "llama3.2"
                async with httpx.AsyncClient(timeout=45.0) as client:
                    r = await client.post(
                        f"{ollama_url}/api/generate",
                        json={"model": model, "prompt": prompt, "stream": False},
                    )
                    r.raise_for_status()
                    answer = r.json().get("response", "")
            if answer.strip():
                return {
                    "answer": answer.strip(),
                    "citations": citations,
                    "provider_used": provider,
                }
        except Exception:
            pass

    # Grounded cross-document offline synthesis
    if not relevant and not tasks:
        return {
            "answer": "Your knowledge library is empty right now. Record a voice session or upload a document in Capture first.",
            "citations": [],
            "provider_used": "offline-heuristic",
        }

    lines: list[str] = []
    all_decisions: list[str] = []
    all_questions: list[str] = []
    number_mentions: dict[str, set[str]] = {}

    for it in relevant:
        st = it.get("structured", {})
        for d in st.get("decisions", []):
            all_decisions.append(f"{d} — [{it['title']}]")
        for q in st.get("questions", []):
            all_questions.append(f"{q} — [{it['title']}]")
        for fig in st.get("entities", {}).get("figures", []):
            number_mentions.setdefault(it["title"], set()).add(fig)

    pending_matching = [
        t for t in tasks
        if t["status"] == "pending"
        and (not q_tokens or any(tok in t["title"].lower() or tok in t.get("item_title", "").lower() for tok in q_tokens) or "pending" in question.lower() or "task" in question.lower())
    ]

    if "pending" in question.lower() or "task" in question.lower() or pending_matching:
        if pending_matching:
            lines.append("**Pending Actions:**")
            for t in pending_matching[:6]:
                due = f" *(Due: {t['due_label']})*" if t.get("due_label") else ""
                lines.append(f"- {t['title']}{due} — *from {t.get('item_title', 'Manual')}*")

    if all_decisions:
        lines.append("\n**Decisions & Agreements Found:**")
        for d in all_decisions[:5]:
            lines.append(f"- {d}")

    # Conflict check across multiple sources if divergent figures or conflicting negatives appear
    if len(relevant) >= 2:
        conflict_notes = _detect_cross_doc_conflicts(relevant)
        if conflict_notes:
            lines.append("\n**Potential Conflicts / Differences Detected:**")
            for cn in conflict_notes:
                lines.append(f"- {cn}")

    if all_questions:
        lines.append("\n**Open Questions / Unresolved:**")
        for q in all_questions[:4]:
            lines.append(f"- {q}")

    lines.append("\n**Most Relevant Saved Sources:**")
    for it in relevant[:4]:
        lines.append(f"- **{it['title']}** ({it.get('detected_domain', 'General')}): {it.get('summary', '')[:160]}")

    return {
        "answer": "\n".join(lines).strip(),
        "citations": citations,
        "provider_used": "offline-heuristic",
    }


def _detect_cross_doc_conflicts(items: list[dict[str, Any]]) -> list[str]:
    notes: list[str] = []
    # Check differing numeric figures/currencies across two items sharing a common topic
    seen_figures: list[tuple[str, set[str]]] = []
    for it in items:
        figs = set(it.get("structured", {}).get("entities", {}).get("figures", []))
        if figs:
            seen_figures.append((it["title"], figs))
    if len(seen_figures) >= 2:
        t1, f1 = seen_figures[0]
        t2, f2 = seen_figures[1]
        if f1 != f2:
            notes.append(
                f"Different figures reported across sources: `{', '.join(sorted(f1))}` in *{t1}* vs `{', '.join(sorted(f2))}` in *{t2}*."
            )

    pos_docs = [it["title"] for it in items if any(w in it.get("extracted_text", "").lower() for w in ("approved", "use sqlite", "local-first"))]
    neg_docs = [it["title"] for it in items if any(w in it.get("extracted_text", "").lower() for w in ("rejected", "cloud only", "cancelled", "dropped"))]
    if pos_docs and neg_docs:
        notes.append(f"Potentially contrasting statements between *{pos_docs[0]}* and *{neg_docs[0]}* — review source excerpts before acting.")
    return notes


def _extract_json_block(raw: str) -> dict[str, Any] | None:
    raw = raw.strip()
    if raw.startswith("```"):
        raw = re.sub(r"^```(?:json)?\s*|\s*```$", "", raw, flags=re.DOTALL).strip()
    try:
        return json.loads(raw)
    except json.JSONDecodeError:
        m = re.search(r"\{.*\}", raw, re.DOTALL)
        if m:
            try:
                return json.loads(m.group(0))
            except json.JSONDecodeError:
                return None
    return None


def _normalize_ai_payload(parsed: dict[str, Any], title_hint: str, provider_used: str) -> dict[str, Any]:
    entities = parsed.get("entities") if isinstance(parsed.get("entities"), dict) else {}
    return {
        "title": str(parsed.get("title") or title_hint or "Analyzed Note")[:100],
        "detected_domain": str(parsed.get("detected_domain") or "General"),
        "summary": str(parsed.get("summary") or ""),
        "highlights": [str(x) for x in parsed.get("highlights", [])][:8],
        "decisions": [str(x) for x in parsed.get("decisions", [])][:6],
        "questions": [str(x) for x in parsed.get("questions", [])][:6],
        "insights": [str(x) for x in parsed.get("insights", [])][:6],
        "entities": {
            "people": [str(x) for x in entities.get("people", [])][:8],
            "dates": [str(x) for x in entities.get("dates", [])][:8],
            "figures": [str(x) for x in entities.get("figures", [])][:8],
            "links": [str(x) for x in entities.get("links", [])][:6],
        },
        "topics": [str(x) for x in parsed.get("topics", [])][:6],
        "adaptive_items": [
            {"label": str(i.get("label", "Note")), "detail": str(i.get("detail", ""))}
            for i in parsed.get("adaptive_items", [])
            if isinstance(i, dict)
        ][:8],
        "tasks": [
            {
                "title": str(t.get("title", "")).strip(),
                "priority": str(t.get("priority", "medium")).lower() if str(t.get("priority", "")).lower() in {"high", "medium", "low"} else "medium",
                "due_label": str(t.get("due_label", "")),
                "source_quote": str(t.get("source_quote", "")),
            }
            for t in parsed.get("tasks", [])
            if isinstance(t, dict) and str(t.get("title", "")).strip()
        ][:12],
        "tags": [str(x).lower().replace(" ", "-") for x in parsed.get("tags", [])][:6],
        "provider_used": provider_used,
    }
