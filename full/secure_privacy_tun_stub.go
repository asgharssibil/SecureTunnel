//go:build !android || !with_gvisor

package libbox

import (
 "fmt"
 "github.com/sagernet/sing-box/common/secureprivacy"
 tun "github.com/sagernet/sing-tun"
)
func securePrivacyOpen(options tun.Options)(tun.Tun,error){
 if gate:=secureprivacy.Acquire();gate!=nil{gate.Close();return nil,fmt.Errorf("privacy packet gate unavailable on this build")}
 return tun.New(options)
}
