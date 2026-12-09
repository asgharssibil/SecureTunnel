"""Generated source wiring checks. QR scanning and clipboard need device tests."""
from pathlib import Path
import sys
root=Path(sys.argv[1])/"app/src/main"
base=root/"java/io/nekohasekai/sfa/secure"
share=(base/"ProfileShareActivity.kt").read_text()
home=(base/"SecureHome.kt").read_text()
manager=(base/"SubscriptionActivity.kt").read_text()
manifest=(root/"AndroidManifest.xml").read_text()
assert 'android:name=".secure.ProfileShareActivity" android:exported="false"' in manifest
assert 'FLAG_SECURE' in share and 'android.content.extra.IS_SENSITIVE' in share
assert 'QRCodeWriter().encode' in share and 'EncodeHintType.CHARACTER_SET to "UTF-8"' in share
assert 'copy(p.url,"VPN subscription")' in share
assert 'sub?.url?.takeIf' in share and 'Libbox.checkConfig(isolated)' in share
assert 'ActivityResultContracts.CreateDocument("application/json")' in share
assert 'ProfileShareActivity.open(ctx,ui.selectedProfileId)' in home
assert 'ProfileShareActivity.open(ctx,p.id)' in home
assert 'ProfileShareActivity.open(ctx,ui.selectedProfileId,r.tag)' in home
assert 'ProfileShareActivity.open(this@SubscriptionActivity,s.profileId)' in manager
assert 'ProfileShareActivity.open(this@SubscriptionActivity,p.id)' in manager
assert 'https://' in share and 'HttpURLConnection' not in share
print("Profile sharing source wiring verified; device tests required")
