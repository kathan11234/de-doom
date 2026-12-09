"""
Pretend to be the partner's phone, for testing the link without a second phone.

  python tools/fake_partner.py pull  CODE                 # show what the real phone sent
  python tools/fake_partner.py push  CODE wire.json       # send a partner state (JSON Wire)
  python tools/fake_partner.py demo  CODE                 # send a ready-made partner state
  python tools/fake_partner.py pick  CODE BREAK_ID OPT... # pick penalties for one of the phone's breaks
  python tools/fake_partner.py decide CODE TARGET yes|no [cutoffMin]

Same crypto as Link.kt: channel = "dd_" + sha256("dedoom-topic:"+code)[:40 hex],
key = sha256("dedoom-key:"+code), AES-256-GCM, body = base64(iv12 || ciphertext+tag).
Needs: pip install cryptography
"""
import base64
import hashlib
import json
import os
import sys
import time
import urllib.request

from cryptography.hazmat.primitives.ciphers.aead import AESGCM

def _server():
    if os.environ.get("DEDOOM_SERVER"):
        return os.environ["DEDOOM_SERVER"]
    props = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "local.properties")
    if os.path.exists(props):
        for line in open(props, encoding="utf-8"):
            if line.startswith("dedoom.server="):
                return line.split("=", 1)[1].strip()
    sys.exit("Set DEDOOM_SERVER or dedoom.server in local.properties")


SERVER = _server()
DEVICE = "FakePartner01"
STATE = os.path.join(os.path.dirname(os.path.abspath(__file__)), ".fake_partner_state.json")


def norm(code):
    return "".join(ch for ch in code.upper() if ch.isalnum())


def channel(code):
    return "dd_" + hashlib.sha256(("dedoom-topic:" + code).encode()).hexdigest()[:40]


def key(code):
    return hashlib.sha256(("dedoom-key:" + code).encode()).digest()


def seal(code, text):
    iv = os.urandom(12)
    return base64.b64encode(iv + AESGCM(key(code)).encrypt(iv, text.encode(), None)).decode()


def open_(code, body):
    raw = base64.b64decode(body)
    return AESGCM(key(code)).decrypt(raw[:12], raw[12:], None).decode()


def pull(code):
    url = f"{SERVER}/c/{channel(code)}?me={DEVICE}&since=0&wait=0"
    data = json.load(urllib.request.urlopen(url, timeout=30))
    out = []
    for it in data["items"]:
        out.append(json.loads(open_(code, it["body"])))
    return out


def push(code, wire):
    req = urllib.request.Request(
        f"{SERVER}/c/{channel(code)}/{DEVICE}", data=seal(code, json.dumps(wire)).encode(), method="PUT"
    )
    return json.load(urllib.request.urlopen(req, timeout=30))


def load_state():
    if os.path.exists(STATE):
        return json.load(open(STATE, encoding="utf-8"))
    return None


def save_state(w):
    json.dump(w, open(STATE, "w", encoding="utf-8"), indent=1)


def now():
    return int(time.time() * 1000)


def demo_wire():
    t = now()
    today = time.strftime("%Y-%m-%d")
    return {
        "v": 1,
        "from": {"id": DEVICE, "name": "Test Partner", "phone": "+91 90000 00000"},
        "ts": t,
        "guardOn": True,
        "streak": 3,
        "live": {"night": False, "studying": True, "workoutDone": True, "studyMin": 40,
                 "wake": "on time", "college": "arrived", "workoutText": "5 push-ups · 5 squats"},
        "days": [{"day": today, "wake": "on time", "college": "arrived", "workout": "done · 5 push-ups", "study": "40 min"}],
        "options": [
            {"id": "optA", "type": "APP_LOCK", "label": "Instagram locked", "pkg": "com.instagram.android"},
            {"id": "optB", "type": "EXTRA_WORKOUT", "label": "Double workout"},
            {"id": "optC", "type": "EARLIER_CUTOFF", "label": "Bedtime 1 hour earlier", "minutes": 60},
        ],
        "breaks": [
            {"id": "STUDY_" + today, "day": today, "rule": "STUDY", "at": t - 60000, "detail": "Study 40 of 360 min"},
            {"id": "WAKE_" + today, "day": today, "rule": "WAKE", "at": t - 50000, "detail": "No wake check",
             "status": "APPEALED", "appeal": "Phone died overnight", "appealAt": t - 40000},
        ],
        "requests": [
            {"id": "reqExam1", "kind": "EXAM", "at": t - 30000, "reason": "Physics test tomorrow", "day": today},
            {"id": "reqSick1", "kind": "SICK", "at": t - 20000, "reason": "Fever", "day": today, "status": "AUTO"},
        ],
        "fitness": [{"month": today[:7], "pushups": 8, "squats": 15, "jogMin": 0}],
    }


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return
    cmd, code = sys.argv[1], norm(sys.argv[2])
    if cmd == "pull":
        for w in pull(code):
            print(json.dumps(w, indent=1, ensure_ascii=False))
    elif cmd == "push":
        w = json.load(open(sys.argv[3], encoding="utf-8"))
        w["ts"] = now()
        save_state(w)
        print(push(code, w))
    elif cmd == "demo":
        w = demo_wire()
        save_state(w)
        print(push(code, w))
    elif cmd == "pick":
        w = load_state() or demo_wire()
        w.setdefault("picks", []).append({"breakId": sys.argv[3], "optionIds": sys.argv[4:], "at": now()})
        w["ts"] = now()
        save_state(w)
        print(push(code, w))
    elif cmd == "decide":
        w = load_state() or demo_wire()
        d = {"targetId": sys.argv[3], "approve": sys.argv[4] == "yes", "at": now()}
        if len(sys.argv) > 5:
            d["cutoffMin"] = int(sys.argv[5])
        w.setdefault("decisions", []).append(d)
        w["ts"] = now()
        save_state(w)
        print(push(code, w))
    else:
        print(__doc__)


if __name__ == "__main__":
    main()
