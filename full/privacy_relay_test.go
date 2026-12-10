//go:build linux

package secureprivacy

import(
 "testing"
 "time"
 "golang.org/x/sys/unix"
)
func TestBidirectionalRelay(t *testing.T){
 c:=&testClassifier{};SetClassifier(c);defer SetClassifier(nil)
 real,err:=unix.Socketpair(unix.AF_UNIX,unix.SOCK_DGRAM|unix.SOCK_CLOEXEC|unix.SOCK_NONBLOCK,0)
 if err!=nil{t.Fatal(err)}
 defer unix.Close(real[0])
 engine,r,err:=OpenRelay(real[1],Acquire());if err!=nil{t.Fatal(err)}
 defer r.Close();defer unix.Close(engine)
 try:=func(from,to int,allow bool){
  t.Helper()
  if _,err:=unix.Write(from,udp4());err!=nil{t.Fatal(err)}
  wait:=150;if allow{wait=1000}
  p:=[]unix.PollFd{{Fd:int32(to),Events:unix.POLLIN}}
  n,err:=unix.Poll(p,wait);if err!=nil{t.Fatal(err)}
  if (n>0)!=allow{t.Fatalf("relay allow=%v poll=%d",allow,n)}
  if allow{b:=make([]byte,128);if n,err:=unix.Read(to,b);err!=nil||n!=28{t.Fatal("relay payload",n,err)}}
 }
 try(real[0],engine,false);try(engine,real[0],false)
 c.open.Store(true);try(real[0],engine,true);try(engine,real[0],true)
 c.open.Store(false);try(real[0],engine,false);try(engine,real[0],false)
 time.Sleep(time.Millisecond)
}
