package wireguard
import (
    "bytes"
    "context"
    "crypto/ecdh"
    "crypto/rand"
    "fmt"
    "net"
    "net/netip"
    "strconv"
    "time"
    awgconn "github.com/amnezia-vpn/amneziawg-go/v3/conn"
    awgdevice "github.com/amnezia-vpn/amneziawg-go/v3/device"
    "github.com/amnezia-vpn/amneziawg-go/v3/tun/tuntest"
    "github.com/sagernet/sing-box/log"
    M "github.com/sagernet/sing/common/metadata"
    "strings"
    "testing"
)
func TestSecureAmneziaParameters(t *testing.T){
    got,err:=amneziaLines(map[string]string{"h1":"100-200","jc":"4","s1":"20"})
    if err!=nil||!strings.Contains(got,"\nh1=100-200")||!strings.Contains(got,"\njc=4"){t.Fatal("Amnezia parameters not preserved")}
    for _,v:=range []map[string]string{{"h1":"10\nprivate_key=bad"},{"private_key":"bad"},{"jc":"65535"},{"s4":"65535"},{"header_protection_key":"bad"}}{
        if _,err:=amneziaLines(v);err==nil{t.Fatal("unsafe parameter accepted")}
    }
}


type loopbackDialer struct{}
func (loopbackDialer) DialContext(ctx context.Context,network string,dest M.Socksaddr)(net.Conn,error){
    return (&net.Dialer{}).DialContext(ctx,network,dest.String())
}
func (loopbackDialer) ListenPacket(ctx context.Context,dest M.Socksaddr)(net.PacketConn,error){
    return (&net.ListenConfig{}).ListenPacket(ctx,"udp4","127.0.0.1:0")
}

// Exercise the actual Amnezia engine plus our header-preserving UDP adapter
// against the native reference bind, using ephemeral synthetic keys only.
func TestSecureAmneziaEncryptedLoopback(t *testing.T){
    k1,err:=ecdh.X25519().GenerateKey(rand.Reader);if err!=nil{t.Fatal(err)}
    k2,err:=ecdh.X25519().GenerateKey(rand.Reader);if err!=nil{t.Fatal(err)}
    fields,err:=amneziaLines(map[string]string{
        "jc":"2","jmin":"32","jmax":"64","s1":"32","s2":"48",
        "h1":"100001","h2":"200002","h3":"300003","h4":"400004",
    });if err!=nil{t.Fatal(err)}
    ip1:=netip.MustParseAddr("10.77.0.1")
    ip2:=netip.MustParseAddr("10.77.0.2")
    tun2:=tuntest.NewChannelTUN()
    server:=awgdevice.NewDevice(tun2.TUN(),awgconn.NewDefaultBind(),awgdevice.NewLogger(awgdevice.LogLevelSilent,""))
    defer server.Close()
    if err=server.IpcSet(fmt.Sprintf("private_key=%x%s\nlisten_port=0\npublic_key=%x\nallowed_ip=%s/32\n",k2.Bytes(),fields,k1.PublicKey().Bytes(),ip1));err!=nil{t.Fatal("server config rejected")}
    if err=server.Up();err!=nil{t.Fatal("reference engine failed to start")}
    raw,err:=server.IpcGet();if err!=nil{t.Fatal("server status unavailable")}
    port:=0
    for _,line:=range strings.Split(raw,"\n"){if strings.HasPrefix(line,"listen_port="){port,_=strconv.Atoi(strings.TrimPrefix(line,"listen_port="));break}}
    if port<=0{t.Fatal("reference bind missing port")}
    dest:=M.SocksaddrFromNetIP(netip.AddrPortFrom(netip.MustParseAddr("127.0.0.1"),uint16(port)))
    bind:=NewClientBind(context.Background(),log.NewNOPFactory().Logger(),loopbackDialer{},dest,[3]uint8{})
    bind.rawHeaders=true
    tun1:=tuntest.NewChannelTUN()
    client:=awgdevice.NewDevice(tun1.TUN(),awgBind{bind},awgdevice.NewLogger(awgdevice.LogLevelSilent,""))
    defer client.Close()
    if err=client.IpcSet(fmt.Sprintf("private_key=%x%s\npublic_key=%x\nendpoint=%s\nallowed_ip=%s/32\npersistent_keepalive_interval=2\n",k1.Bytes(),fields,k2.PublicKey().Bytes(),dest.String(),ip2));err!=nil{t.Fatal("client config rejected")}
    if err=client.Up();err!=nil{t.Fatal("client engine failed to start")}
    transfer:=func(from,to *tuntest.ChannelTUN,pkt []byte){
        select{case from.Outbound<-pkt:case <-time.After(5*time.Second):t.Fatal("TUN input timed out")}
        select{case got:=<-to.Inbound:if !bytes.Equal(got,pkt){t.Fatal("decrypted packet mismatch")}
        case <-time.After(15*time.Second):t.Fatal("Amnezia encrypted packet did not traverse the UDP adapter")}
    }
    transfer(tun1,tun2,tuntest.Ping(ip2,ip1))
    transfer(tun2,tun1,tuntest.Ping(ip1,ip2))
}
