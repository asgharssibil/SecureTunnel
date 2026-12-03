package wireguard

import (
    "encoding/hex"
    "encoding/json"
    "fmt"
    "net/netip"
    "sort"
    "strconv"
    "strings"
    "sync"

    "github.com/amnezia-vpn/amneziawg-go/v3/conn"
    awgdevice "github.com/amnezia-vpn/amneziawg-go/v3/device"
    awgtun "github.com/amnezia-vpn/amneziawg-go/v3/tun"
    wgconn "github.com/sagernet/wireguard-go/conn"
    "github.com/sagernet/sing/common/metadata"
    "github.com/sagernet/sing/service"
    "github.com/sagernet/sing/service/pause"
)

// Preserve Amnezia's complete datagram, including its non-WireGuard header.
// The wrapped sing-box dialer owns socket protection and network selection.
type awgBind struct { wgconn.Bind }
func (b awgBind) Open(port uint16) ([]conn.ReceiveFunc,uint16,error) {
    fs,p,err:=b.Bind.Open(port)
    if err!=nil{return nil,p,err}
    out:=make([]conn.ReceiveFunc,0,len(fs))
    for _,f:=range fs{
        recv:=f
        out=append(out,func(bufs [][]byte,sizes []int,eps []conn.Endpoint)(int,error){
            tmp:=make([]wgconn.Endpoint,len(eps))
            n,err:=recv(bufs,sizes,tmp)
            for i:=0;i<n;i++{eps[i]=tmp[i]}
            return n,err
        })
    }
    return out,p,nil
}
func (b awgBind) Send(bufs [][]byte,ep conn.Endpoint)error{return b.Bind.Send(bufs,ep,0)}
func (b awgBind) ParseEndpoint(s string)(conn.Endpoint,error){return b.Bind.ParseEndpoint(s)}

type awgTun struct{
    *returnDeviceWrapper
    events chan awgtun.Event
    once sync.Once
}
func (t *awgTun) Events()<-chan awgtun.Event{return t.events}
func (t *awgTun) Close()error{
    var err error
    t.once.Do(func(){close(t.events);err=t.returnDeviceWrapper.Close()})
    return err
}
type awgSession struct{device *awgdevice.Device}
var activeAmnezia sync.Map
type amneziaHealth struct {
    Handshake int64 `json:"handshake"`
    Rx uint64 `json:"rx"`
    Tx uint64 `json:"tx"`
}

// Expose only counters and handshake timestamps; never return raw UAPI.
func SecureAmneziaHealth() string {
    out:=map[string]amneziaHealth{}
    activeAmnezia.Range(func(k,v any)bool{
        s:=v.(*awgSession)
        raw,err:=s.device.IpcGet()
        if err!=nil{return true}
        var h amneziaHealth
        for _,line:=range strings.Split(raw,"\n"){
            key,value,ok:=strings.Cut(line,"=")
            if !ok{continue}
            switch key{
            case "last_handshake_time_sec":
                n,_:=strconv.ParseInt(value,10,64);if n>h.Handshake{h.Handshake=n}
            case "rx_bytes":
                n,_:=strconv.ParseUint(value,10,64);h.Rx+=n
            case "tx_bytes":
                n,_:=strconv.ParseUint(value,10,64);h.Tx+=n
            }
        }
        out[k.(string)]=h
        return true
    })
    b,err:=json.Marshal(out);if err!=nil{return "{}"};return string(b)
}

func amneziaLines(values map[string]string)(string,error){
    allowed:=map[string]bool{
        "jc":true,"jmin":true,"jmax":true,"s1":true,"s2":true,"s3":true,"s4":true,
        "h1":true,"h2":true,"h3":true,"h4":true,"i1":true,"i2":true,"i3":true,"i4":true,"i5":true,
        "header_protection_key":true,"content_padding_addition":true,"rekey_after_time":true,
        "rekey_timeout":true,"reject_after_time":true,"keepalive_timeout":true,
        "max_handshake_attempts":true,"random_trailers":true,"disable_cookies":true,
    }
    keys:=make([]string,0,len(values))
    for k,v:=range values{
        if !allowed[k]||len(v)==0||len(v)>8192||strings.ContainsAny(v,"\r\n\x00"){return "",fmt.Errorf("unsupported or malformed Amnezia parameter")}
        // Bound memory/packet amplification from untrusted imported configurations.
        switch k{
        case "jc","jmin","jmax","s1","s2","s3","s4":
            n,err:=strconv.ParseUint(v,10,16)
            if err!=nil||n>4096||(k=="jc"&&n>128){return "",fmt.Errorf("Amnezia padding/junk exceeds supported limit")}
        case "header_protection_key":
            key,err:=hex.DecodeString(v)
            if err!=nil||len(key)!=32{return "",fmt.Errorf("invalid Amnezia header key")}
        case "content_padding_addition","random_trailers":
            // The upstream parser validates the latter. Limit padding ranges.
            if k=="content_padding_addition"{
                for _,part:=range strings.Split(v,"-"){n,err:=strconv.ParseUint(part,10,16);if err!=nil||n>4096{return "",fmt.Errorf("invalid Amnezia content padding")}}
            }
        }
        keys=append(keys,k)
    }
    sort.Strings(keys)
    var s strings.Builder
    for _,k:=range keys{s.WriteString("\n"+k+"="+values[k])}
    return s.String(),nil
}

func (e *Endpoint) startAmnezia() error {
    // Client-mode only. Never silently emulate Amnezia with regular WireGuard.
    if e.options.System||e.options.ListenPort!=0{return fmt.Errorf("Amnezia client requires userspace mode and automatic listen port")}
    lines,err:=amneziaLines(e.options.Amnezia)
    if err!=nil{return err}
    ipc:=e.ipcConf+lines
    dest:=metadata.Socksaddr{Addr:netip.IPv4Unspecified()}
    peers:=append([]peerConfig(nil),e.peers...)
    for i:=range peers{
        p:=&peers[i]
        if p.reserved!=([3]uint8{}){return fmt.Errorf("WireGuard reserved bytes are incompatible with Amnezia headers")}
        if p.destination.IsDomain(){
            addresses,resolveErr:=e.options.ResolvePeer(p.destination.Fqdn)
            if resolveErr!=nil||len(addresses)==0{return fmt.Errorf("Amnezia peer DNS resolution failed")}
            address:=addresses[0]
            // IPv4-only configurations commonly use a dual-stack server hostname.
            // Prefer a usable IPv4 endpoint, matching the imported client profile.
            for _,candidate:=range addresses{if candidate.Is4(){address=candidate;break}}
            p.endpoint=netip.AddrPortFrom(address,p.destination.Port)
        }
        if !p.endpoint.IsValid(){return fmt.Errorf("Amnezia peer endpoint is required")}
        ipc+=p.GenerateIpcLines()
    }
    if len(peers)==1{dest=metadata.SocksaddrFromNetIP(peers[0].endpoint)}
    bind:=NewClientBind(e.options.Context,e.options.Logger,e.options.Dialer,dest,[3]uint8{})
    bind.rawHeaders=true
    if err=e.tunDevice.Start();err!=nil{return err}
    t:=&awgTun{returnDeviceWrapper:e.returnDevice,events:make(chan awgtun.Event)}
    // Never log raw UAPI: it contains private keys and provider credentials.
    logger:=&awgdevice.Logger{Verbosef:awgdevice.DiscardLogf,Errorf:func(string,...any){
        e.options.Logger.Debug("AmneziaWG engine reported an error")
    }}
    d:=awgdevice.NewDevice(t,awgBind{bind},logger)
    if err=d.IpcSet(ipc);err!=nil{d.Close();return fmt.Errorf("AmneziaWG rejected its configuration")}
    if err=d.Up();err!=nil{d.Close();return fmt.Errorf("AmneziaWG could not start")}
    e.awg=&awgSession{device:d}
    activeAmnezia.Store(e.options.Tag,e.awg)
    e.pause=service.FromContext[pause.Manager](e.options.Context)
    if e.pause!=nil{e.pauseCallback=e.pause.RegisterCallback(e.onPauseUpdated)}
    return nil
}
