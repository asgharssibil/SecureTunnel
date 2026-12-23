package secureprivacy

import (
 "encoding/json"
 "io"
 "sync"
 "sync/atomic"
 "time"
)

// Nonnegative results are permitted guarded UIDs. Other permitted UIDs use
// AllowedOther. Unknown or blocked UIDs never enter either VPN engine.
const (
 DeniedUnknown int32 = -1
 DeniedGuarded int32 = -2
 AllowedOther int32 = -3
)

type Classifier interface {
 ClassifyFlow(protocol int32, sourceAddress string, sourcePort int32, destinationAddress string, destinationPort int32) int32
 AllowGuardedUid(uid int32) bool
}
type tracked struct {uid int32; closer io.Closer}
type state struct {
 classifier Classifier
 retired atomic.Bool
 active atomic.Int64
 passed,blocked,unknown,closed atomic.Uint64
 mu sync.Mutex
 tracked map[uint64]tracked
 sweeping bool
 serial uint64
 done chan struct{}
}
var current atomic.Pointer[state]
var swapMu sync.Mutex

// Every existing gate keeps its own generation. Retired gates deny all;
// replacing a policy can never convert an existing filtered TUN to passthrough.
func SetClassifier(c Classifier) {
 swapMu.Lock()
 old:=current.Load()
 if old!=nil {old.retired.Store(true);close(old.done)}
 var next *state
 if c!=nil {next=&state{classifier:c,tracked:make(map[uint64]tracked),done:make(chan struct{})}}
 current.Store(next)
 swapMu.Unlock()
 if old!=nil {old.recheck()}

}

func classify(s *state,f Flow) (result int32) {
 result=DeniedUnknown
 if s==nil||s.retired.Load() {return}
 defer func(){if recover()!=nil{result=DeniedUnknown}}()
 return s.classifier.ClassifyFlow(int32(f.Protocol),f.Source.Addr().String(),int32(f.Source.Port()),f.Destination.Addr().String(),int32(f.Destination.Port()))
}
func allowUid(s *state,uid int32) (ok bool) {
 if s==nil||s.retired.Load(){return false}
 defer func(){if recover()!=nil{ok=false}}()
 return s.classifier.AllowGuardedUid(uid)
}
func allowed(decision int32)bool {return decision>=0||decision==AllowedOther}
func (s *state) sweep(){
 ticker:=time.NewTicker(200*time.Millisecond);defer ticker.Stop()
 for {
  select{case <-s.done:return;case <-ticker.C:}
  s.mu.Lock()
  if len(s.tracked)==0 {s.sweeping=false;s.mu.Unlock();return}
  s.mu.Unlock()
  s.recheck()
 }
}
func (s *state) recheck(){
 s.mu.Lock()
 snapshot:=make(map[uint64]tracked,len(s.tracked))
 for id,v:=range s.tracked{snapshot[id]=v}
 s.mu.Unlock()
 for id,v:=range snapshot {
  if allowUid(s,v.uid){continue}
  s.mu.Lock()
  _,ok:=s.tracked[id]
  if ok{delete(s.tracked,id)}
  s.mu.Unlock()
  if ok{s.closed.Add(1);_ = v.closer.Close()}
 }
}
// Revoke is also called on the Android window/lock transition. The packet
// gate independently checks the lease on every packet.
func Recheck(){if s:=current.Load();s!=nil{s.recheck()}}

type Gate struct{s *state;closed atomic.Bool}
func Acquire()*Gate{
 s:=current.Load()
 if s==nil{return nil}
 s.active.Add(1)
 return &Gate{s:s}
}
func(g *Gate) Close(){if g!=nil&&g.closed.CompareAndSwap(false,true){g.s.active.Add(-1)}}
func(g *Gate) Allow(packet []byte,incoming bool)bool{
 if g==nil{return true}
 s:=g.s
 if g.closed.Load()||s.retired.Load(){s.blocked.Add(1);return false}
 f,ok:=ParsePacket(packet,incoming)
 if !ok{s.blocked.Add(1);s.unknown.Add(1);return false}
 d:=classify(s,f)
 if allowed(d)&&!s.retired.Load()&&!g.closed.Load(){
  if d<0||allowUid(s,d){s.passed.Add(1);return true}
 }
 s.blocked.Add(1)
 if d==DeniedUnknown{s.unknown.Add(1)}
 return false
}
// Track is used only at the compatible TUN inbound. Guarded stream and
// datagram associations are closed on policy revocation, not merely stalled
// at the packet gate. All registrations are bounded and removed on close.
func Track(f Flow,closer io.Closer)(release func(),ok bool){
 s:=current.Load()
 if s==nil{return func(){},true}
 d:=classify(s,f)
 if d==AllowedOther{return func(){},!s.retired.Load()}
 if d<0||!allowUid(s,d){return func(){},false}
 s.mu.Lock()
 if s.retired.Load()||len(s.tracked)>=8192{s.mu.Unlock();return func(){},false}
 s.serial++;id:=s.serial
 s.tracked[id]=tracked{d,closer}
 // Start on demand under the same lock as the empty-set check. Native
 // packet-only tunnels and idle sessions need no periodic sweep.
 if !s.sweeping {s.sweeping=true;go s.sweep()}
 s.mu.Unlock()
 if !allowUid(s,d){s.recheck();return func(){},false}
 return func(){s.mu.Lock();delete(s.tracked,id);s.mu.Unlock()},true
}
func AllowFlow(f Flow)bool{
 s:=current.Load()
 if s==nil{return true}
 d:=classify(s,f)
 return allowed(d)&&!s.retired.Load()&&(d<0||allowUid(s,d))
}
func Stats()string{
 s:=current.Load()
 if s==nil{return "{}"}
 s.mu.Lock();n:=len(s.tracked);s.mu.Unlock()
 b,_:=json.Marshal(map[string]any{"active_filters":s.active.Load(),"passed_packets":s.passed.Load(),"blocked_packets":s.blocked.Load(),"unknown_packets":s.unknown.Load(),"closed_associations":s.closed.Load(),"tracked_associations":n})
 return string(b)
}
