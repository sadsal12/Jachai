"""Builds the bilingual (bn + en) verdict payloads. Every verdict the API returns goes through here."""
from typing import Optional

from . import config

_BN_DIGITS = str.maketrans("0123456789", "০১২৩৪৫৬৭৮৯")

TITLES = {
    "AI_GENERATED": {"en": "Likely fake", "bn": "সম্ভবত ভুয়া"},
    "LIKELY_AUTHENTIC": {"en": "Looks real", "bn": "আসল মনে হচ্ছে"},
    "KNOWN_HOAX": {"en": "Known hoax", "bn": "পরিচিত গুজব"},
    "NO_KNOWN_MATCH": {"en": "Not a known hoax", "bn": "পরিচিত গুজব নয়"},
}
VERDICTS = {"AI_GENERATED": "red", "KNOWN_HOAX": "red", "LIKELY_AUTHENTIC": "green", "NO_KNOWN_MATCH": "green"}


def bn_num(value) -> str:
    return str(value).translate(_BN_DIGITS)


def _clip(x: float, lo: float = 0.0, hi: float = 1.0) -> float:
    return max(lo, min(hi, float(x)))


def _payload(label: str, confidence: float, explanation: dict, engine: str, **extra) -> dict:
    return {
        "verdict": VERDICTS[label],
        "label": label,
        "confidence": round(_clip(confidence), 3),
        "title": TITLES[label],
        "explanation": explanation,
        "engine": engine,
        **extra,
    }


def visual_result(kind: str, fake_prob: float, engine: str, frames: Optional[int] = None,
                  extracted_text: Optional[str] = None) -> dict:
    fake_prob = _clip(fake_prob)
    is_fake = fake_prob >= config.FAKE_THRESHOLD
    # Short, plain sentences: the app shows only the reader's language, to people of every age.
    what_en = "video" if kind == "video" else "photo"
    what_bn = "ভিডিওতে" if kind == "video" else "ছবিতে"
    frames_en = f", {frames} frames checked" if frames else ""
    frames_bn = f" ({bn_num(frames)}টি ফ্রেম দেখা হয়েছে)" if frames else ""

    if is_fake:
        label, confidence = "AI_GENERATED", fake_prob
        en = f"Signs of AI or editing found in this {what_en}{frames_en}."
        bn = f"এই {what_bn} এআই বা এডিটের লক্ষণ পাওয়া গেছে{frames_bn}।"
    else:
        label, confidence = "LIKELY_AUTHENTIC", 1 - fake_prob
        en = f"No signs of AI found{frames_en}. A real {what_en} can still have a false caption."
        bn = f"এআই-এর কোনো লক্ষণ পাওয়া যায়নি{frames_bn}। তবে আসল {'ভিডিও' if kind == 'video' else 'ছবি'}ও ভুল কথায় ছড়ানো হতে পারে।"

    return _payload(label, confidence, {"en": en, "bn": bn}, engine, kind=kind,
                    fake_probability=round(fake_prob, 3), frames_analyzed=frames,
                    extracted_text=extracted_text or None)


def hoax_result(entry: dict, similarity: float, extracted_text: Optional[str] = None) -> dict:
    # Scale similarity above the threshold into a 0.75–0.99 confidence band.
    span = max(1e-6, 1 - config.HOAX_THRESHOLD)
    confidence = 0.75 + 0.24 * _clip((similarity - config.HOAX_THRESHOLD) / span)
    en = f"“{entry['claim_en']}” is false. {entry['fact_en']}"
    bn = f"“{entry['claim_bn']}” মিথ্যা। {entry['fact_bn']}"
    return _payload("KNOWN_HOAX", confidence, {"en": en, "bn": bn}, "hoax_db", kind="text",
                    matched_claim={"id": entry["id"], "claim_en": entry["claim_en"],
                                   "claim_bn": entry["claim_bn"], "similarity": round(similarity, 3)},
                    extracted_text=extracted_text or None)


def no_match_result(best_similarity: float, extracted_text: Optional[str] = None) -> dict:
    # Deliberately modest confidence: "not in our database" is not the same as "true".
    confidence = 0.6 - 0.2 * _clip(best_similarity)
    en = "It's not in our list of known hoaxes. Check it yourself before sharing."
    bn = "এটি আমাদের পরিচিত গুজবের তালিকায় নেই। শেয়ার করার আগে নিজে যাচাই করুন।"
    return _payload("NO_KNOWN_MATCH", confidence, {"en": en, "bn": bn}, "hoax_db", kind="text",
                    extracted_text=extracted_text or None)
