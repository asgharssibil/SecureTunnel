//go:build android && with_gvisor

package libbox

import (
 "fmt"
 "github.com/sagernet/sing-box/common/secureprivacy"
 tun "github.com/sagernet/sing-tun"
 "golang.org/x/sys/unix"
)
type privacyTun struct{
 tun.GVisorTun
 relay *secureprivacy.Relay
 name string
}
func(t *privacyTun) Name()(string,error){return t.name,nil}
func(t *privacyTun) Close()error{t.relay.Close();return t.GVisorTun.Close()}
func securePrivacyOpen(options tun.Options)(tun.Tun,error){
 gate:=secureprivacy.Acquire()
 if gate==nil{return tun.New(options)}
 name:=options.Name
 fd,relay,err:=secureprivacy.OpenRelay(options.FileDescriptor,gate)
 if err!=nil{return nil,fmt.Errorf("privacy packet relay: %w",err)}
 options.FileDescriptor=fd
 options.GSO=false
 engine,err:=tun.New(options)
 if err!=nil{relay.Close();_ = unix.Close(fd);return nil,err}
 g,ok:=engine.(tun.GVisorTun)
 if !ok{relay.Close();_ = engine.Close();return nil,fmt.Errorf("privacy mode requires gVisor TUN")}
 return &privacyTun{GVisorTun:g,relay:relay,name:name},nil
}
