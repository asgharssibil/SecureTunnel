//go:build android

package libbox

import (
    "encoding/json"
    "fmt"
    "strconv"
    "strings"
    "sync"

    "github.com/amnezia-vpn/amneziawg-go/v3/conn"
    "github.com/amnezia-vpn/amneziawg-go/v3/device"
    "github.com/amnezia-vpn/amneziawg-go/v3/tun"
    "golang.org/x/sys/unix"
)

// A fresh protected socket is required on every native bind, including rebind.
// Never return a usable UDP bind if Android refused socket protection.
type SecureSocketProtector interface {
    ProtectSocket(fd int32) bool
}
type secureProtectedBind struct {
    *conn.StdNetBind
    protector SecureSocketProtector
}
func (b *secureProtectedBind) Open(port uint16)([]conn.ReceiveFunc,uint16,error){
    f,p,err:=b.StdNetBind.Open(port)
    if err!=nil{return nil,0,err}
    err=b.StdNetBind.SecureProtectSockets(func(fd int)error{
        if b.protector==nil||!b.protector.ProtectSocket(int32(fd)){return fmt.Errorf("Android VPN socket protection failed")}
        return nil
    })
    if err!=nil{_ = b.StdNetBind.Close();return nil,0,err}
    return f,p,nil
}

type secureDirectState struct {
    dev *device.Device
    tag string
}
var secureDirectMu sync.Mutex
var secureDirect *secureDirectState

// The Java VpnService retains its original ParcelFileDescriptor. Go owns
// exactly one duplicate. This is the native Android TUN, not a virtual stack.
func SecureDirectStart(fd int32, uapi string, tag string, protector SecureSocketProtector) error{
    secureDirectMu.Lock()
    defer secureDirectMu.Unlock()
    if secureDirect!=nil{return fmt.Errorf("direct engine already running")}
    if fd<0||protector==nil||len(uapi)==0||len(uapi)>262144||len(tag)==0{return fmt.Errorf("invalid direct tunnel request")}
    dup,err:=unix.Dup(int(fd))
    if err!=nil{return fmt.Errorf("could not duplicate Android TUN")}
    // Pinned upstream helper is patched to consume the fd even on failure.
    t,_,err:=tun.CreateUnmonitoredTUNFromFD(dup)
    if err!=nil{return fmt.Errorf("could not open native Android TUN")}
    bind:=&secureProtectedBind{conn.NewStdNetBind().(*conn.StdNetBind),protector}
    d:=device.NewDevice(securePrivacyAWG(t),bind,device.NewLogger(device.LogLevelSilent,""))
    if err=d.IpcSet(uapi);err!=nil{d.Close();return fmt.Errorf("native client configuration rejected")}
    if err=d.Up();err!=nil{d.Close();return fmt.Errorf("native engine or protected UDP bind failed")}
    secureDirect=&secureDirectState{dev:d,tag:tag}
    return nil
}

func SecureDirectStop(){
    secureDirectMu.Lock()
    defer secureDirectMu.Unlock()
    if secureDirect!=nil{s:=secureDirect;secureDirect=nil;s.dev.Close()}
}

func SecureDirectRebind()error{
    secureDirectMu.Lock()
    defer secureDirectMu.Unlock()
    if secureDirect==nil{return nil}
    if err:=secureDirect.dev.BindUpdate();err!=nil{return fmt.Errorf("native UDP rebind failed")}
    return nil
}

// IpcGet contains secrets. Only the following aggregate counters leave Go.
func SecureDirectHealth()string{
    secureDirectMu.Lock()
    defer secureDirectMu.Unlock()
    if secureDirect==nil{return "{}"}
    stats:=map[string]any{"direct":true,"handshake":int64(0),"rx":uint64(0),"tx":uint64(0)}
    raw,err:=secureDirect.dev.IpcGet()
    if err==nil{
        var hs int64
        var rx,tx uint64
        for _,line:=range strings.Split(raw,"\n"){
            k,v,ok:=strings.Cut(line,"=");if !ok{continue}
            switch k{
            case "last_handshake_time_sec":
                n,_:=strconv.ParseInt(v,10,64);if n>hs{hs=n}
            case "rx_bytes":
                n,_:=strconv.ParseUint(v,10,64);rx+=n
            case "tx_bytes":
                n,_:=strconv.ParseUint(v,10,64);tx+=n
            }
        }
        stats["handshake"]=hs;stats["rx"]=rx;stats["tx"]=tx
    }
    out,err:=json.Marshal(map[string]any{secureDirect.tag:stats})
    if err!=nil{return "{}"}
    return string(out)
}
