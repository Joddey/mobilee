"""
Konumlu Hatırlatıcı - EVREN ara sunucusu (proxy)

Neden var?
  * EVREN API anahtarı APK'nın içine konmaz (APK açılıp anahtar çalınabilir). Anahtar yalnızca burada.
  * Uygulama genel amaçlı bir sohbet ucuna değil, yalnızca iki dar uca erişir: /parse ve /suggest.
    İstem (prompt) sunucuda durur, böylece proxy başkaları tarafından bedava LLM olarak kullanılamaz.
  * Uygulamadan koordinat gelmez; yalnızca hatırlatma metni ve yer adları gelir.

Ortam değişkenleri (.env.example dosyasına bakın):
  EVREN_BASE_URL   OpenAI uyumlu taban adres (ör. https://<evren-adresi>/v1)
  EVREN_API_KEY    EVREN API anahtarı
  EVREN_MODEL      Kullanılacak model adı (EVREN panelindeki adıyla)
  APP_TOKEN        Uygulamanın X-App-Token başlığında göndereceği paylaşılan jeton
  MOCK             1 ise EVREN çağrılmaz, kural tabanlı sahte yanıt döner (anahtarsız geliştirme)
"""
from __future__ import annotations

import json
import os
import re
import time
from collections import defaultdict, deque
from typing import Literal, Optional

import httpx
from fastapi import FastAPI, Header, HTTPException, Request
from pydantic import BaseModel, Field, ValidationError, field_validator

EVREN_BASE_URL = os.getenv("EVREN_BASE_URL", "").rstrip("/")
EVREN_API_KEY = os.getenv("EVREN_API_KEY", "")
EVREN_MODEL = os.getenv("EVREN_MODEL", "")
APP_TOKEN = os.getenv("APP_TOKEN", "degistir-beni")
MOCK = os.getenv("MOCK", "0") == "1" or not (EVREN_BASE_URL and EVREN_API_KEY and EVREN_MODEL)
RATE_PER_MIN = int(os.getenv("RATE_PER_MIN", "30"))

app = FastAPI(title="Konumlu Hatırlatıcı EVREN Proxy", version="1.0")

GUNLER = ["pazartesi", "salı", "çarşamba", "perşembe", "cuma", "cumartesi", "pazar"]
YER_TURLERI = [
    "market", "eczane", "fırın", "banka", "atm", "postane", "kargo", "hastane", "kırtasiye",
    "kitapçı", "benzinlik", "kafe", "restoran", "kuaför", "spor salonu", "kütüphane", "kasap",
    "manav", "terzi", "cami", "durak", "metro", "otopark", "park", "avm", "pazar",
    "ev", "iş", "okul", "diğer",
]


# ---------------------------------------------------------------- şemalar
class ParsedReminder(BaseModel):
    gorev: str = Field(min_length=1, max_length=160)
    yer_turu: Optional[str] = None
    yer_adi: Optional[str] = None
    gun: Optional[str] = None
    tetikleme: Literal["giris", "cikis"] = "giris"
    tekrar: bool = False

    @field_validator("gun")
    @classmethod
    def _gun(cls, v):
        if v is None:
            return None
        v = v.strip().lower()
        if v in ("", "null", "her gün", "hergün", "her gun"):
            return None
        return v if v in GUNLER else None

    @field_validator("yer_turu")
    @classmethod
    def _tur(cls, v):
        if v is None:
            return None
        v = v.strip().lower()
        return v or None


class ParseIn(BaseModel):
    text: str = Field(min_length=2, max_length=300)
    today: Optional[str] = None
    saved_places: list[str] = Field(default_factory=list, max_length=50)


class ParseOut(BaseModel):
    raw: str
    result: ParsedReminder
    mock: bool


class HistoryItem(BaseModel):
    task: str = Field(max_length=160)
    place: str = Field(max_length=80)
    place_type: Optional[str] = None
    weekday: str
    count: int = Field(ge=1, le=1000)


class SuggestIn(BaseModel):
    history: list[HistoryItem] = Field(max_length=40)
    existing: list[str] = Field(default_factory=list, max_length=60)


class Suggestion(ParsedReminder):
    metin: str = Field(min_length=1, max_length=200)


class SuggestOut(BaseModel):
    raw: str
    suggestions: list[Suggestion]
    mock: bool


# ---------------------------------------------------------------- istemler
PARSE_SYSTEM = f"""Sen bir mobil hatırlatma uygulamasının ayrıştırıcısısın.
Kullanıcının Türkçe cümlesinden YER, ZAMAN ve GÖREV bilgisini çıkar.
YALNIZCA şu JSON nesnesini döndür, başka hiçbir metin yazma:
{{"gorev": string, "yer_turu": string|null, "yer_adi": string|null, "gun": string|null, "tetikleme": "giris"|"cikis", "tekrar": boolean}}

Kurallar:
- gorev: yapılacak iş, kısa ve emir kipinde ("Süt al", "Annemin ilaçlarını al"). Yer ve gün ifadelerini görevden çıkar.
- yer_turu: şu listeden biri: {", ".join(YER_TURLERI)}. Uymuyorsa "diğer".
- yer_adi: cümlede belirli bir yer adı geçiyorsa (ör. "Migros", "kampüsteki kırtasiye") o; kullanıcının kayıtlı yerlerinden biriyle eşleşiyorsa kayıtlı adı aynen yaz; yoksa null.
- gun: {", ".join(GUNLER)} veya null. "yarın" gibi göreli ifadeleri verilen bugünün gününe göre çevir.
- tetikleme: "çıkınca/çıkarken/ayrılınca" -> "cikis"; "varınca/uğrayınca/gidince/gelince" -> "giris".
- tekrar: "her", "her zaman", "her cuma" gibi ifadeler varsa true.
"""

PARSE_EXAMPLES = [
    ("Bugün: salı. Kayıtlı yerler: Ev, İş\nCümle: Markete uğrayınca süt al",
     '{"gorev": "Süt al", "yer_turu": "market", "yer_adi": null, "gun": null, "tetikleme": "giris", "tekrar": false}'),
    ("Bugün: salı. Kayıtlı yerler: Ev, İş\nCümle: Cuma eczaneye uğrayınca annemin ilaçlarını al",
     '{"gorev": "Annemin ilaçlarını al", "yer_turu": "eczane", "yer_adi": null, "gun": "cuma", "tetikleme": "giris", "tekrar": false}'),
    ("Bugün: perşembe. Kayıtlı yerler: Ev, İş, Okul\nCümle: Yarın işten çıkarken kargoyu almayı unutma",
     '{"gorev": "Kargoyu al", "yer_turu": "iş", "yer_adi": "İş", "gun": "cuma", "tetikleme": "cikis", "tekrar": false}'),
]

SUGGEST_SYSTEM = """Sen bir konumlu hatırlatma uygulamasının öneri motorusun.
Kullanıcının hatırlatma geçmişi özetini alırsın (görev, yer, gün, kaç kez).
Tekrarlayan alışkanlıkları bul ve en fazla 3 öneri üret. Zaten var olan hatırlatmaları önerme.
Öneri metni samimi, kısa ve soru biçiminde olsun ("Her cuma eczaneye uğruyorsun, bunu tekrarlayan bir hatırlatma yapayım mı?").
YALNIZCA şu JSON'u döndür:
{"oneriler": [{"metin": string, "gorev": string, "yer_turu": string|null, "yer_adi": string|null, "gun": string|null, "tetikleme": "giris"|"cikis", "tekrar": true}]}
Örüntü yoksa {"oneriler": []} döndür."""


# ---------------------------------------------------------------- yardımcılar
_hits: dict[str, deque] = defaultdict(deque)


def guard(request: Request, token: Optional[str]):
    if token != APP_TOKEN:
        raise HTTPException(401, "Geçersiz uygulama jetonu")
    ip = request.client.host if request.client else "?"
    q = _hits[ip]
    now = time.time()
    while q and now - q[0] > 60:
        q.popleft()
    if len(q) >= RATE_PER_MIN:
        raise HTTPException(429, "Çok fazla istek, biraz bekleyin")
    q.append(now)


def extract_json(text: str) -> dict:
    """Model bazen ```json blokları veya açıklama ekler; ilk dengeli { ... } nesnesini al."""
    text = re.sub(r"```(?:json)?", "", text).strip()
    start = text.find("{")
    if start < 0:
        raise ValueError("Yanıtta JSON yok")
    depth, in_str, esc = 0, False, False
    for i in range(start, len(text)):
        c = text[i]
        if in_str:
            if esc:
                esc = False
            elif c == "\\":
                esc = True
            elif c == '"':
                in_str = False
        elif c == '"':
            in_str = True
        elif c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return json.loads(text[start:i + 1])
    raise ValueError("JSON tamamlanmamış")


async def call_evren(messages: list[dict]) -> str:
    # Düşünen modellerde düşünme + cevap aynı max_tokens bütçesini paylaşır: kısa JSON için düşünmeyi kapat
    payload = {"model": EVREN_MODEL, "messages": messages, "temperature": 0, "max_tokens": 2048}
    if "evren" in EVREN_BASE_URL:
        payload["thinking"] = False
    headers = {"Authorization": f"Bearer {EVREN_API_KEY}"}
    async with httpx.AsyncClient(timeout=30) as client:
        r = await client.post(f"{EVREN_BASE_URL}/chat/completions", json=payload, headers=headers)
    if r.status_code != 200:
        raise HTTPException(502, f"EVREN hata döndürdü: HTTP {r.status_code}")
    try:
        return r.json()["choices"][0]["message"]["content"]
    except (KeyError, IndexError, ValueError):
        raise HTTPException(502, "EVREN yanıtı beklenen biçimde değil")


# ---------------------------------------------------------------- sahte (MOCK) mod
def _ascii(s: str) -> str:
    return s.translate(str.maketrans("ıİşŞçÇğĞüÜöÖ", "iIsScCgGuUoO")).lower()


MOCK_TYPES = {
    "market": ["market", "migros", "bim", "a101", "şok", "bakkal", "süpermarket"],
    "eczane": ["eczane"], "fırın": ["fırın", "firin"], "banka": ["banka"], "atm": ["atm"],
    "postane": ["ptt", "postane"], "kargo": ["kargo"], "kırtasiye": ["kırtasiye"],
    "kafe": ["kafe", "cafe", "kahveci"], "spor salonu": ["spor salonu", "gym"],
    "benzinlik": ["benzinlik", "benzin"], "kütüphane": ["kütüphane"], "ev": ["ev", "eve", "evden", "evde"],
    "iş": ["iş", "işe", "işten", "ofis"], "okul": ["okul", "kampüs", "fakülte", "üniversite"],
}


def mock_parse(text: str, today: Optional[str], saved: list[str]) -> dict:
    t = text.strip()
    low = t.lower()
    words = re.findall(r"\w+", low)
    yer_turu = None
    for tur, keys in MOCK_TYPES.items():
        if any(w.startswith(_ascii(k)) or w.startswith(k) for k in keys for w in words if len(k) > 2 or w == k):
            yer_turu = tur
            break
    gun = None
    for g in sorted(GUNLER, key=len, reverse=True):
        if g in low:
            gun = g
            break
    if "yarın" in low and today in GUNLER:
        gun = GUNLER[(GUNLER.index(today) + 1) % 7]
    tetikleme = "cikis" if re.search(r"çık|ayrıl", low) else "giris"
    yer_adi = next((p for p in saved if p and re.search(rf"\b{re.escape(p.lower())}", low)), None)
    gorev = re.split(r"(?:uğrayınca|varınca|gidince|gelince|çıkınca|çıkarken|ayrılınca)\s*", t, maxsplit=1)
    gorev = gorev[-1].strip() if len(gorev) > 1 else t
    gorev = re.sub(r"\s*(almayı )?unutma$", "", gorev, flags=re.I)
    gorev = gorev[:1].upper() + gorev[1:] if gorev else t
    return {"gorev": gorev, "yer_turu": yer_turu or "diğer", "yer_adi": yer_adi, "gun": gun,
            "tetikleme": tetikleme, "tekrar": bool(re.search(r"\bher\b", low))}


def mock_suggest(history: list[HistoryItem], existing: list[str]) -> dict:
    out = []
    for h in sorted(history, key=lambda x: -x.count):
        if h.count >= 2 and h.task not in existing:
            out.append({"metin": f"{h.weekday.capitalize()} günleri sık sık \"{h.place}\" konumuna uğruyorsun. \"{h.task}\" için her {h.weekday} tekrarlayan bir hatırlatma yapayım mı?",
                        "gorev": h.task, "yer_turu": h.place_type, "yer_adi": None, "gun": h.weekday,
                        "tetikleme": "giris", "tekrar": True})
        if len(out) == 3:
            break
    return {"oneriler": out}


# ---------------------------------------------------------------- uçlar
@app.get("/health")
def health():
    return {"ok": True, "mock": MOCK, "model": None if MOCK else EVREN_MODEL}


@app.post("/parse", response_model=ParseOut)
async def parse(body: ParseIn, request: Request, x_app_token: Optional[str] = Header(None)):
    guard(request, x_app_token)
    today = (body.today or "").lower() or None
    if MOCK:
        data = mock_parse(body.text, today, body.saved_places)
        raw = json.dumps(data, ensure_ascii=False, indent=2)
    else:
        user = f"Bugün: {today or 'bilinmiyor'}. Kayıtlı yerler: {', '.join(body.saved_places) or 'yok'}\nCümle: {body.text}"
        msgs = [{"role": "system", "content": PARSE_SYSTEM}]
        for u, a in PARSE_EXAMPLES:
            msgs += [{"role": "user", "content": u}, {"role": "assistant", "content": a}]
        msgs.append({"role": "user", "content": user})
        raw = await call_evren(msgs)
        try:
            data = extract_json(raw)
        except (ValueError, json.JSONDecodeError) as e:
            raise HTTPException(422, f"EVREN yanıtı JSON değil: {e}")
    try:
        result = ParsedReminder(**data)
    except ValidationError as e:
        raise HTTPException(422, f"EVREN yanıtı doğrulanamadı: {e.errors()[0]['msg']}")
    return ParseOut(raw=raw, result=result, mock=MOCK)


@app.post("/suggest", response_model=SuggestOut)
async def suggest(body: SuggestIn, request: Request, x_app_token: Optional[str] = Header(None)):
    guard(request, x_app_token)
    if not body.history:
        return SuggestOut(raw="{}", suggestions=[], mock=MOCK)
    if MOCK:
        data = mock_suggest(body.history, body.existing)
        raw = json.dumps(data, ensure_ascii=False)
    else:
        summary = "\n".join(f"- {h.task} | {h.place} ({h.place_type or '?'}) | {h.weekday} | {h.count} kez" for h in body.history)
        existing = "\n".join(f"- {e}" for e in body.existing) or "yok"
        raw = await call_evren([
            {"role": "system", "content": SUGGEST_SYSTEM},
            {"role": "user", "content": f"Geçmiş:\n{summary}\n\nMevcut hatırlatmalar:\n{existing}"},
        ])
        try:
            data = extract_json(raw)
        except (ValueError, json.JSONDecodeError):
            data = {"oneriler": []}
    suggestions = []
    for s in data.get("oneriler", [])[:3]:
        try:
            suggestions.append(Suggestion(**s))
        except ValidationError:
            continue
    return SuggestOut(raw=raw, suggestions=suggestions, mock=MOCK)
