"""Translate the Android app's English strings into Kannada and Hindi with Bedrock (ADR-040).

    python -m scripts.translate_android_strings      # writes android/app/src/main/res/values-{kn,hi}/strings.xml

Placeholders (%1$s, %1$d, %%) must survive exactly, otherwise that string stays in English. Re-run after adding strings.
"""

from __future__ import annotations

import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path

import boto3

from app.core.config import get_settings

RES = Path(__file__).resolve().parents[2] / "android" / "app" / "src" / "main" / "res"
LANGS = {"kn": "Kannada", "hi": "Hindi"}
PH = re.compile(r"%\d\$[sd]|%%")
KEEP_ENGLISH = {"app_name", "language_telugu", "language_english", "language_kannada", "language_hindi",
                "option1_number", "option2_number"}


def unescape(v: str) -> str:
    return v.replace("\\'", "'").replace('\\"', '"')


def escape(v: str) -> str:
    return v.replace("&", "&amp;").replace("<", "&lt;").replace("'", "\\'").replace('"', '\\"')


def main() -> None:
    s = get_settings()
    client = boto3.client("bedrock-runtime", region_name=s.aws_region)
    src = ET.parse(RES / "values" / "strings.xml").getroot()
    strings = {e.get("name"): unescape(e.text or "") for e in src.findall("string")}
    todo = {k: v for k, v in strings.items() if k not in KEEP_ENGLISH}
    for code, name in LANGS.items():
        out: dict[str, str] = {}
        items = list(todo.items())
        for i in range(0, len(items), 60):
            batch = dict(items[i:i + 60])
            prompt = (f"Translate these Android app strings for Indian farmers into simple, natural {name}. "
                      "The assistant is 'Raithanna' and the farmer is addressed as 'Babai' (transliterate both). "
                      "Keep placeholders like %1$s, %1$d and %% exactly. Keep 'PCM', 'data.gov.in', 'OTP', 'Kaggle' and "
                      "'AGMARKNET' as they are. Return only a JSON object with the same keys.\n" + json.dumps(batch, ensure_ascii=False))
            resp = client.converse(modelId=s.bedrock_model_id, messages=[{"role": "user", "content": [{"text": prompt}]}],
                                   inferenceConfig={"maxTokens": 8000})
            text = "".join(b.get("text", "") for b in resp["output"]["message"]["content"])
            got = json.loads(re.search(r"\{.*\}", text, re.S).group(0))
            for k, en in batch.items():
                t = str(got.get(k) or "")
                out[k] = t if t and sorted(PH.findall(t)) == sorted(PH.findall(en)) else en
        lines = ['<?xml version="1.0" encoding="utf-8"?>', f"<!-- Machine-translated from values/strings.xml ({name}) by "
                 "backend/scripts/translate_android_strings.py; placeholders checked. -->", "<resources>"]
        lines += [f'    <string name="{k}">{escape(out[k])}</string>' for k in todo]
        lines.append("</resources>")
        d = RES / f"values-{code}"
        d.mkdir(exist_ok=True)
        (d / "strings.xml").write_text("\n".join(lines) + "\n", encoding="utf-8")
        kept = sum(1 for k in todo if out[k] == todo[k])
        print(f"values-{code}/strings.xml: {len(todo)} strings, {kept} kept in English")


if __name__ == "__main__":
    main()
