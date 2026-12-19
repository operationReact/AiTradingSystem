"""Write public FCM browser config before Flutter web build; no service-account keys."""
import json
import os
from pathlib import Path

out = Path("web/minttick-firebase-config.js")
raw = os.getenv("MINTTICK_FIREBASE_OPTIONS", "")
if not raw or not os.getenv("MINTTICK_FIREBASE_VAPID_KEY", ""):
    out.write_text("self.MINTTICK_FIREBASE_WEB_CONFIG = null;\n")
else:
    values = json.loads(raw)["web"]
    required = ("apiKey", "appId", "messagingSenderId", "projectId")
    if not all(isinstance(values.get(k), str) and values[k] for k in required):
        raise ValueError("Invalid Firebase Web config")
    allow = (*required, "authDomain", "storageBucket")
    out.write_text("self.MINTTICK_FIREBASE_WEB_CONFIG = " +
                   json.dumps({k: values[k] for k in allow if k in values}) + ";\n")
