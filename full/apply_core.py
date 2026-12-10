from pathlib import Path
import sys
root=Path(sys.argv[1])
def replace(p,a,b):
    f=root/p
    s=f.read_text()
    assert a in s, (p,a)
    f.write_text(s.replace(a,b,1))
option="option/group.go"
replace(option, "type URLTestOutboundOptions struct {", 'type URLTestOutboundOptions struct {\n\tStrategy string `json:"strategy,omitempty"`')
group="protocol/group/urltest.go"
replace(group, "type URLTest struct {", "type URLTest struct {\n\troundRobin bool\n\troundRobinCounter atomic.Uint64")
replace(group, "outbound := &URLTest{", '''if options.Strategy != "" && options.Strategy != "lowest" && options.Strategy != "round-robin" {
        return nil, E.New("unknown URLTest strategy")
    }
    outbound := &URLTest{
        roundRobin: options.Strategy == "round-robin",''')
# Keep Selected() non-mutating for status reporting; only actual connection resolution rotates.
replace(group, "func (s *URLTest) AttachConnection", '''// SelectConnection selects a healthy member for each new TCP connection or UDP association.
func (s *URLTest) SelectConnection(network string) adapter.Outbound {
    if !s.roundRobin || s.group == nil {
        return s.Selected(network)
    }
    healthy := make([]adapter.Outbound, 0, len(s.group.outbounds))
    for _, detour := range s.group.outbounds {
        if !common.Contains(detour.Network(), network) {
            continue
        }
        h := s.group.history.LoadURLTestHistory(RealTag(detour, network))
        if h != nil && h.Delay > 0 && time.Since(h.Time) <= 2*s.group.interval {
            healthy = append(healthy, detour)
        }
    }
    if len(healthy) == 0 {
        // Until tests finish, use the normal URLTest fallback, never direct routing.
        return s.Selected(network)
    }
    idx := (s.roundRobinCounter.Add(1) - 1) % uint64(len(healthy))
    return healthy[idx]
}

func (s *URLTest) AttachConnection''')
replace(group, "\tif outbound == nil {\n\t\toutbound, _ = s.group.Select(network)\n\t}\n\tif outbound == nil {", "\tif s.roundRobin {\n\t\toutbound = s.SelectConnection(N.NetworkName(network))\n\t}\n\tif outbound == nil {\n\t\toutbound, _ = s.group.Select(network)\n\t}\n\tif outbound == nil {")
replace(group, "outbound := s.group.selectedOutboundUDP.Load()\n\tif outbound == nil {", "outbound := s.group.selectedOutboundUDP.Load()\n\tif s.roundRobin {\n\t\toutbound = s.SelectConnection(N.NetworkUDP)\n\t}\n\tif outbound == nil {")
route="route/route.go"
replace(route, "\t\toutbound = group.Selected(network)", """\t\tif balance, ok := group.(interface { SelectConnection(string) adapter.Outbound }); ok {
            outbound = balance.SelectConnection(network)
        } else {
            outbound = group.Selected(network)
        }""")


# v0.12: a second, pinned native AmneziaWG engine behind the same sing-box endpoint.
import shutil
overlay = Path(__file__).parent
wg = root / "transport/wireguard"
shutil.copy2(overlay / "secure_awg.go", wg / "secure_awg.go")
shutil.copy2(overlay / "secure_awg_test.go", wg / "secure_awg_test.go")
replace("option/wireguard.go", "type WireGuardEndpointOptions struct {", 'type WireGuardEndpointOptions struct {\n\tAmnezia map[string]string '+chr(96)+'json:"amnezia,omitempty"'+chr(96))
replace("transport/wireguard/endpoint_options.go", "type EndpointOptions struct {", "type EndpointOptions struct {\n\tAmnezia map[string]string")
replace("protocol/wireguard/endpoint.go", "Context:         ctx,", "Context:         ctx,\n\t\tAmnezia: options.Amnezia,")
replace("protocol/wireguard/endpoint.go", "return w.endpoint.Lookup(address) != nil", "return w.endpoint.HasPeer(address)")
ep="transport/wireguard/endpoint.go"
replace(ep, "type Endpoint struct {", "type Endpoint struct {\n\tawg *awgSession")
replace(ep, "func NewEndpoint(options EndpointOptions) (*Endpoint, error) {", """func NewEndpoint(options EndpointOptions) (*Endpoint, error) {
    if options.Amnezia != nil {
        if _,err:=amneziaLines(options.Amnezia);err!=nil{return nil,err}
        if options.System||options.ListenPort!=0{return nil,E.New("Amnezia userspace client requires automatic listen port")}
    }""")
replace(ep, "\tvar bind conn.Bind", "\tif e.options.Amnezia != nil {return e.startAmnezia()}\n\tvar bind conn.Bind")
replace(ep, 'return E.Cause(err, "setup wireguard: \\n", ipcConf.String())', 'return E.New("WireGuard configuration rejected")')
replace(ep, "\tif e.device != nil {\n\t\te.device.Down()", "\tif e.awg != nil {e.awg.device.Close();e.awg=nil;return nil}\n\tif e.device != nil {\n\t\te.device.Down()")
replace(ep, "func (e *Endpoint) Lookup(address netip.Addr) *device.Peer {", """func (e *Endpoint) HasPeer(address netip.Addr) bool {
    if e.awg!=nil{
        for _,p:=range e.allowedAddress{if p.Contains(address){return true}}
        return false
    }
    return e.Lookup(address)!=nil
}

func (e *Endpoint) Lookup(address netip.Addr) *device.Peer {""")
replace(ep, "func (e *Endpoint) BindUpdate() error {\n", "func (e *Endpoint) BindUpdate() error {\n\tif e.awg!=nil{return e.awg.device.BindUpdate()}\n")
replace(ep, "\tif e.device == nil {\n\t\treturn\n\t}\n\tif e.pause.IsNetworkPaused()", """    if e.awg!=nil{
        if e.pause.IsNetworkPaused(){_ = e.awg.device.Down()}else{_ = e.awg.device.Up()}
        return
    }
    if e.device == nil {
        return
    }
    if e.pause.IsNetworkPaused()""")
# Raw headers must never be zeroed by the existing WireGuard reserved-byte handling.
bind="transport/wireguard/client_bind.go"
replace(bind, "type ClientBind struct {", "type ClientBind struct {\n\trawHeaders bool")
replace(bind, "if n > 3 {", "if n > 3 && !c.rawHeaders {")
replace(bind, "if len(buf) > 3 {", "if len(buf) > 3 && !c.rawHeaders {")
# The native packet-port fast path feeds the Amnezia device's ordinary TUN reader.
stack="transport/wireguard/device_stack.go"
replace(stack, "type stackDevice struct {", "type stackDevice struct {\n\tawgOutbound chan []byte")
replace(stack, "packetOutbound: make(chan *buf.Buffer, 256),", "packetOutbound: make(chan *buf.Buffer, 256),\n\t\tawgOutbound: make(chan []byte, 128),")
replace(stack, "case packet := <-w.packetOutbound:", """case packet := <-w.awgOutbound:
        if len(bufs)==0||offset<0||offset>len(bufs[0])||len(packet)>len(bufs[0])-offset{return 0,nil}
        sizes[0]=copy(bufs[0][offset:],packet)
        return 1,nil
    case packet := <-w.packetOutbound:""")
replace(stack, "func (w *stackDevice) Write(bufs [][]byte, offset int)", """func (w *stackDevice) queueAmnezia(packet []byte) error {
    select {case <-w.done:return os.ErrClosed;default:}
    select{
        case <-w.done:return os.ErrClosed
        case w.awgOutbound<-append([]byte(nil),packet...):return nil
        default:return E.New("Amnezia packet queue full")
    }
}

func (w *stackDevice) Write(bufs [][]byte, offset int)""")
replace("transport/wireguard/port.go", "func (e *Endpoint) WritePackets(packets [][]byte) error {", """func (e *Endpoint) WritePackets(packets [][]byte) error {
    if e.awg!=nil{
        q,ok:=e.tunDevice.(interface{queueAmnezia([]byte) error})
        if !ok{return E.New("Amnezia packet port unavailable")}
        for _,p:=range packets{if len(p)>0{if err:=q.queueAmnezia(p);err!=nil{return err}}}
        return nil
    }""")


# v0.12.3: export native Amnezia handshake/counters, not configuration secrets.
shutil.copy2(overlay / "secure_awg_health_libbox.go", root / "experimental/libbox/secure_awg_health.go")
replace(ep, "if e.awg != nil {e.awg.device.Close();e.awg=nil;return nil}", "if e.awg != nil {activeAmnezia.CompareAndDelete(e.options.Tag,e.awg);e.awg.device.Close();e.awg=nil;return nil}")
# Native AWG receive loops must see net.ErrClosed on close, including during network rebind.
replace(bind, "case <-c.done:\n\t\t\treturn\n\t\tdefault:", "case <-c.done:\n\t\t\tif c.rawHeaders {err=net.ErrClosed}\n\t\t\treturn\n\t\tdefault:")
replace(bind, "case <-c.done:\n\t\tdefault:\n\t\t\tc.logger.Error(E.Cause(err, \"read packet\"))", "case <-c.done:\n\t\t\tif c.rawHeaders {err=net.ErrClosed}\n\t\tdefault:\n\t\t\tc.logger.Error(E.Cause(err, \"read packet\"))")

# AWG uses its regular userspace TCP/UDP stack rather than the unverified
# direct flow shortcut, preserving the configured local source address.
replace("protocol/wireguard/endpoint.go", "\tstarted        atomic.Bool", "\tstarted        atomic.Bool\n\tsecureAmnezia bool")
replace("protocol/wireguard/endpoint.go", "\t\tlocalAddresses: options.Address,", "\t\tlocalAddresses: options.Address,\n\t\tsecureAmnezia: options.Amnezia != nil,")
replace("protocol/wireguard/endpoint.go", "func (w *Endpoint) PreMatchFlow(network string, destination netip.Addr) adapter.PreMatchAction {\n", "func (w *Endpoint) PreMatchFlow(network string, destination netip.Addr) adapter.PreMatchAction {\n\tif w.secureAmnezia {return adapter.PreMatchContinue}\n")


# v0.12.4: gomobile entrypoint for the official native Android TUN path.
shutil.copy2(overlay / "secure_direct_android.go", root / "experimental/libbox/secure_direct_android.go")

# App Privacy Guard: one packet policy shared by the compatibility and native paths.
privacy = root / "common/secureprivacy"
privacy.mkdir(parents=True, exist_ok=True)
for source, target in (
    ("privacy_packet.go","packet.go"), ("privacy_policy.go","policy.go"),
    ("privacy_relay_linux.go","relay_linux.go"), ("privacy_packet_test.go","packet_test.go"),
    ("privacy_relay_test.go","relay_linux_test.go"),
):
    shutil.copy2(overlay / source, privacy / target)
for name in ("secure_privacy_binding.go","secure_privacy_tun_android.go","secure_privacy_tun_stub.go","secure_privacy_awg_android.go"):
    shutil.copy2(overlay / name, root / "experimental/libbox" / name)
replace("experimental/libbox/service.go", "return tun.New(*options)", "return securePrivacyOpen(*options)")
replace("protocol/tun/inbound.go", '"github.com/sagernet/sing-box/common/taskmonitor"', '"github.com/sagernet/sing-box/common/taskmonitor"\n\t"github.com/sagernet/sing-box/common/secureprivacy"')
for kind, proto in (("Connection",6),("PacketConnection",17)):
    typ = "net.Conn" if kind == "Connection" else "N.PacketConn"
    anchor = f"func (t *Inbound) New{kind}Ex(ctx context.Context, conn {typ}, source M.Socksaddr, destination M.Socksaddr, onClose N.CloseHandlerFunc) {{"
    replace("protocol/tun/inbound.go", anchor, anchor + f"""
    release, allowed := secureprivacy.Track(secureprivacy.Flow{{Protocol:{proto},Source:source.AddrPort(),Destination:destination.AddrPort()}}, conn)
    if !allowed {{
        N.CloseOnHandshakeFailure(conn,onClose,E.New("privacy policy blocked connection"))
        return
    }}
    onClose = N.AppendClose(onClose,func(error){{release()}})
""")
anchor = "func (t *Inbound) NewDNSPacket(payload []byte, source M.Socksaddr, destination M.Socksaddr, writer N.PacketWriter) {"
replace("protocol/tun/inbound.go", anchor, anchor + "\n\tif !secureprivacy.AllowFlow(secureprivacy.Flow{Protocol:17,Source:source.AddrPort(),Destination:destination.AddrPort()}) {return}\n")
