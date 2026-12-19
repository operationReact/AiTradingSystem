"""After flutter create --platforms=ios, prepare public Firebase plist and APNs entitlement.
Requires a real iOS app ID, Push Notifications capability and a matching signing profile.
Run with MINTTICK_FIREBASE_OPTIONS and MINTTICK_APS_ENVIRONMENT (development/production).
"""
import json
import os
import plistlib
from pathlib import Path

raw = os.environ.get("MINTTICK_FIREBASE_OPTIONS", "")
if not raw:
    raise SystemExit("Firebase iOS config missing")
options = json.loads(raw)["ios"]
runner = Path("ios/Runner")
project = Path("ios/Runner.xcodeproj/project.pbxproj")
if not runner.is_dir() or project.stat().st_size < 1000:
    raise SystemExit("Generate the iOS Runner project first")
env = os.environ.get("MINTTICK_APS_ENVIRONMENT", "development")
if env not in ("development", "production"):
    raise SystemExit("Invalid APNs environment")
entitlements_path = runner / "Runner.entitlements"
entitlements = plistlib.loads(entitlements_path.read_bytes()) if entitlements_path.exists() else {}
entitlements["aps-environment"] = env
entitlements_path.write_bytes(plistlib.dumps(entitlements))
info = runner / "Info.plist"
data = plistlib.loads(info.read_bytes())
data["UIBackgroundModes"] = sorted(set(data.get("UIBackgroundModes", [])) | {"remote-notification"})
info.write_bytes(plistlib.dumps(data))
# Set signing entitlement on all Runner build configurations, not on test targets.
text = project.read_text()
if "CODE_SIGN_ENTITLEMENTS = Runner/Runner.entitlements;" not in text:
    import re
    text, count = re.subn(r'(PRODUCT_BUNDLE_IDENTIFIER = (?![^;]*RunnerTests)[^;]+;\s*\n)(\s*PRODUCT_NAME = "\$\(TARGET_NAME\)";)', r'\1\t\t\t\tCODE_SIGN_ENTITLEMENTS = Runner/Runner.entitlements;\n\2', text)
    if count == 0:
        raise SystemExit("Runner build settings not recognized; set CODE_SIGN_ENTITLEMENTS in Xcode")
    project.write_text(text)
print("APNs entitlement prepared; verify the registered bundle ID matches", options["iosBundleId"])
