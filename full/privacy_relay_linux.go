//go:build linux

package secureprivacy

import (
 "errors"
 "fmt"
 "sync"
 "golang.org/x/sys/unix"
)

// Relay retains the genuine Android TUN descriptor. The engine is given only
// a datagram socket: it has no path to read/write the real TUN around the gate.
type Relay struct{
 real,peer int
 gate *Gate
 done chan struct{}
 stopOnce,closeOnce sync.Once
 wg sync.WaitGroup
}
func OpenRelay(real int,gate *Gate)(int,*Relay,error){
 if real<0||gate==nil{
  if real>=0{_ = unix.Close(real)}
  if gate!=nil{gate.Close()}
  return -1,nil,fmt.Errorf("privacy relay requires TUN and active gate")
 }
 if err:=unix.SetNonblock(real,true);err!=nil{
  _ = unix.Close(real);gate.Close();return -1,nil,err
 }
 pair,err:=unix.Socketpair(unix.AF_UNIX,unix.SOCK_DGRAM|unix.SOCK_CLOEXEC|unix.SOCK_NONBLOCK,0)
 if err!=nil{_ = unix.Close(real);gate.Close();return -1,nil,err}
 r:=&Relay{real:real,peer:pair[1],gate:gate,done:make(chan struct{})}
 r.wg.Add(2)
 go r.pump(real,pair[1],false)
 go r.pump(pair[1],real,true)
 return pair[0],r,nil
}
func(r *Relay) stop(){r.stopOnce.Do(func(){r.gate.Close();close(r.done)})}
func(r *Relay) Close(){r.closeOnce.Do(func(){r.stop();r.wg.Wait();_ = unix.Close(r.peer);_ = unix.Close(r.real)})}
func(r *Relay) pump(from,to int,incoming bool){
 defer r.wg.Done()
 defer r.stop()
 b:=make([]byte,65536)
 poll:=[]unix.PollFd{{Fd:int32(from),Events:unix.POLLIN}}
 for{
  select{case <-r.done:return;default:}
  n,err:=unix.Poll(poll,100)
  if errors.Is(err,unix.EINTR){continue}
  if err!=nil{return}
  if n==0{continue}
  if poll[0].Revents&(unix.POLLERR|unix.POLLHUP|unix.POLLNVAL)!=0{return}
  if poll[0].Revents&unix.POLLIN==0{continue}
  n,err=unix.Read(from,b)
  if errors.Is(err,unix.EAGAIN)||errors.Is(err,unix.EINTR){continue}
  if err!=nil||n<=0{return}
  if !r.gate.Allow(b[:n],incoming){continue}
  select{case <-r.done:return;default:}
  // Never queue a previously allowed packet for later retry after revocation.
  sent,err:=unix.Write(to,b[:n])
  if errors.Is(err,unix.EAGAIN)||errors.Is(err,unix.ENOBUFS)||errors.Is(err,unix.EINTR){continue}
  if err!=nil||sent!=n{return}
 }
}
