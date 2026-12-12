"""
Firebase Cloud Messaging (HTTP v1) for push.py: sign in to Google with the service-account key and
send one data-only message to one phone. Standard library plus `cryptography` (already a server
library), no Google SDK.

Only these addresses are ever called: the key's token_uri (https://oauth2.googleapis.com/token) and
https://fcm.googleapis.com/v1/projects/<project>/messages:send. Messages carry no user data, only
"something changed" (see push.py). Nothing here logs tokens, keys or message bodies.
"""
import base64
import json
import time
import urllib.error
import urllib.parse
import urllib.request

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding

SCOPE = "https://www.googleapis.com/auth/firebase.messaging"
TOKEN_URI = "https://oauth2.googleapis.com/token"
SEND_URI = "https://fcm.googleapis.com/v1/projects/{project}/messages:send"
TIMEOUT = 10

OK, GONE, RETRY, FAILED = "ok", "gone", "retry", "failed"


def http(method, url, headers, body):
    """The real transport: (status, body text). Network errors are status 0."""
    req = urllib.request.Request(url, data=body, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT) as r:
            return r.status, r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode("utf-8", "replace")
    except (urllib.error.URLError, OSError):
        return 0, ""


def b64url(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).decode().rstrip("=")


class Key:
    """A Firebase service-account key (the JSON file from the Firebase console)."""

    def __init__(self, info: dict):
        for field in ("project_id", "client_email", "private_key", "private_key_id"):
            if not isinstance(info.get(field), str) or not info[field]:
                raise ValueError(f"service-account key without {field}")
        if info.get("type") != "service_account":
            raise ValueError("not a service-account key")
        self.project = info["project_id"]
        self.email = info["client_email"]
        self.key_id = info["private_key_id"]
        self.token_uri = info.get("token_uri") or TOKEN_URI
        if self.token_uri != TOKEN_URI:
            raise ValueError("unexpected token_uri")
        self._pem = serialization.load_pem_private_key(info["private_key"].encode(), password=None)

    @classmethod
    def from_file(cls, path):
        with open(path, encoding="utf-8") as f:
            return cls(json.load(f))

    def assertion(self, now: int) -> str:
        """A signed JWT (RS256) asking Google for an access token for FCM, valid one hour."""
        header = {"alg": "RS256", "typ": "JWT", "kid": self.key_id}
        claims = {"iss": self.email, "scope": SCOPE, "aud": self.token_uri, "iat": now, "exp": now + 3600}
        signing = b64url(json.dumps(header, separators=(",", ":")).encode()) + "." + \
            b64url(json.dumps(claims, separators=(",", ":")).encode())
        sig = self._pem.sign(signing.encode(), padding.PKCS1v15(), hashes.SHA256())
        return signing + "." + b64url(sig)


class Sender:
    """Sends data-only messages; keeps the access token until five minutes before it runs out."""

    def __init__(self, key: Key, transport=http, clock=time.time):
        self.key, self.transport, self.clock = key, transport, clock
        self._access, self._until = None, 0.0

    def _token(self, force=False):
        now = self.clock()
        if self._access and not force and now < self._until:
            return self._access
        body = urllib.parse.urlencode({
            "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer",
            "assertion": self.key.assertion(int(now)),
        }).encode()
        status, text = self.transport("POST", self.key.token_uri,
                                      {"Content-Type": "application/x-www-form-urlencoded"}, body)
        if status != 200:
            self._access = None
            return None
        try:
            out = json.loads(text)
            self._access = out["access_token"]
            self._until = now + max(60, int(out.get("expires_in", 3600)) - 300)
        except (ValueError, KeyError, TypeError):
            self._access = None
        return self._access

    def send(self, token: str, data: dict, high: bool) -> str:
        """OK, GONE (the phone's token is no longer valid: forget it), RETRY (later) or FAILED."""
        message = {"message": {
            "token": token,
            "data": {k: str(v) for k, v in data.items()},
            "android": {"priority": "HIGH" if high else "NORMAL", "collapse_key": "changes", "ttl": "86400s"},
        }}
        body = json.dumps(message, separators=(",", ":")).encode()
        for attempt in (0, 1):
            access = self._token(force=attempt == 1)
            if access is None:
                return RETRY
            status, text = self.transport("POST", SEND_URI.format(project=self.key.project),
                                          {"Authorization": "Bearer " + access,
                                           "Content-Type": "application/json"}, body)
            if status == 200:
                return OK
            if status == 401 and attempt == 0:
                continue  # the access token was refused: get a new one once
            return classify(status, text)
        return RETRY


def classify(status, text):
    """FCM v1 errors: a token Google no longer knows is GONE; overload and outages are RETRY."""
    low = (text or "").lower()
    if status == 404 or "unregistered" in low:
        return GONE
    if status == 400 and "registration token" in low:
        return GONE
    if status in (0, 429) or status >= 500:
        return RETRY
    return FAILED
