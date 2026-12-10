package libbox

import "github.com/sagernet/sing-box/common/secureprivacy"

// Android supplies current UID ownership and a short-lived foreground lease.
type SecurePrivacyClassifier interface{
 ClassifyFlow(protocol int32, sourceAddress string, sourcePort int32, destinationAddress string, destinationPort int32) int32
 AllowGuardedUid(uid int32) bool
}
func SecurePrivacySetClassifier(c SecurePrivacyClassifier){secureprivacy.SetClassifier(c)}
func SecurePrivacyRecheck(){secureprivacy.Recheck()}
func SecurePrivacyStats()string{return secureprivacy.Stats()}
