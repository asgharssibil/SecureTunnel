package secureprivacy

import(
 "encoding/binary"
 "net/netip"
 "sync/atomic"
 "testing"
 "time"
)
type testClassifier struct{open atomic.Bool}
func(c *testClassifier) ClassifyFlow(_ int32,_ string,_ int32,_ string,_ int32)int32{if c.open.Load(){return 12345};return DeniedGuarded}
func(c *testClassifier) AllowGuardedUid(uid int32)bool{return uid==12345&&c.open.Load()}
type testCloser struct{closed atomic.Bool}
func(c *testCloser) Close()error{c.closed.Store(true);return nil}
func udp4()[]byte{
 p:=make([]byte,28);p[0]=0x45;p[9]=17
 binary.BigEndian.PutUint16(p[2:],28)
 copy(p[12:16],[]byte{10,0,0,1});copy(p[16:20],[]byte{1,1,1,1})
 binary.BigEndian.PutUint16(p[20:],12345);binary.BigEndian.PutUint16(p[22:],53);binary.BigEndian.PutUint16(p[24:],8)
 return p
}
func TestPacketParsing(t *testing.T){
 p:=udp4();f,ok:=ParsePacket(p,false)
 if !ok||f.Protocol!=17||f.Source!=netip.MustParseAddrPort("10.0.0.1:12345")||f.Destination!=netip.MustParseAddrPort("1.1.1.1:53"){t.Fatal("IPv4 UDP tuple")}
 reverse,ok:=ParsePacket(p,true);if !ok||reverse.Source!=f.Destination||reverse.Destination!=f.Source{t.Fatal("reverse tuple")}
 p[6]=0x20;if _,ok=ParsePacket(p,false);ok{t.Fatal("fragment allowed")}
 p=udp4();p[24]=0xff;if _,ok=ParsePacket(p,false);ok{t.Fatal("invalid UDP length")}
 p=udp4();p[9]=1;if _,ok=ParsePacket(p,false);ok{t.Fatal("unattributable ICMP")}
 p6:=make([]byte,56);p6[0]=0x60;p6[6]=60;binary.BigEndian.PutUint16(p6[4:],16)
 a:=netip.MustParseAddr("fd00::1").As16();b:=netip.MustParseAddr("2001:4860::1").As16()
 copy(p6[8:24],a[:]);copy(p6[24:40],b[:]);p6[40]=17;p6[41]=0
 binary.BigEndian.PutUint16(p6[48:],12345);binary.BigEndian.PutUint16(p6[50:],443);binary.BigEndian.PutUint16(p6[52:],8)
 if f,ok=ParsePacket(p6,false);!ok||f.Destination.Port()!=443{t.Fatal("IPv6 extension and UDP")}
 p6[6]=44;if _,ok=ParsePacket(p6,false);ok{t.Fatal("IPv6 fragment allowed")}
 tcp:=make([]byte,40);copy(tcp[:20],udp4()[:20]);tcp[9]=6;binary.BigEndian.PutUint16(tcp[2:],40)
 binary.BigEndian.PutUint16(tcp[20:],12345);binary.BigEndian.PutUint16(tcp[22:],443);tcp[32]=0x50
 if f,ok=ParsePacket(tcp,false);!ok||f.Protocol!=6{t.Fatal("TCP tuple")}
 tcp[32]=0x10;if _,ok=ParsePacket(tcp,false);ok{t.Fatal("invalid TCP header")}
}
func TestGuardAndRevocation(t *testing.T){
 c:=&testClassifier{};SetClassifier(c);defer SetClassifier(nil)
 g:=Acquire();defer g.Close()
 if g.Allow(udp4(),false)||g.Allow(udp4(),true){t.Fatal("background allowed")}
 c.open.Store(true)
 if !g.Allow(udp4(),false)||!g.Allow(udp4(),true){t.Fatal("foreground blocked")}
 f,_:=ParsePacket(udp4(),false);closer:=&testCloser{}
 release,ok:=Track(f,closer);if !ok{t.Fatal("track rejected")};defer release()
 c.open.Store(false);Recheck()
 if !closer.closed.Load()||g.Allow(udp4(),false)||g.Allow(udp4(),true){t.Fatal("revocation failed")}
 c.open.Store(true);SetClassifier(c)
 if g.Allow(udp4(),false){t.Fatal("retired gate leaked")}
}
func FuzzParsePacket(f *testing.F){
 f.Add(udp4());f.Add([]byte{});f.Fuzz(func(t *testing.T,p []byte){ParsePacket(p,false);ParsePacket(p,true)})
}

func TestSweepSleepsAndRearms(t *testing.T) {
 c:=&testClassifier{}
 c.open.Store(true)
 SetClassifier(c)
 defer SetClassifier(nil)
 s:=current.Load()
 sweeping:=func()bool{s.mu.Lock();defer s.mu.Unlock();return s.sweeping}
 if sweeping(){t.Fatal("sweep started without associations")}
 f,_:=ParsePacket(udp4(),false)
 for i:=0;i<2;i++{
  c.open.Store(true)
  closer:=&testCloser{}
  release,ok:=Track(f,closer)
  if !ok||!sweeping(){t.Fatal("sweep did not start")}
  c.open.Store(false)
  deadline:=time.Now().Add(4*time.Second)
  for sweeping()&&time.Now().Before(deadline){time.Sleep(10*time.Millisecond)}
  if !closer.closed.Load()||sweeping(){t.Fatal("idle sweep or revocation failed")}
  release()
 }
}
