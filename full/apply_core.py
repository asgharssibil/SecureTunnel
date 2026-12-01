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
