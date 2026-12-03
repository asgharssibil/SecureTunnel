//go:build android || linux

package conn

import (
    "fmt"
    "net"
)

// Use the reference engine's own socket implementation and batching. Android
// protection is applied after socket creation, before Open returns to the
// engine. Every existing socket must be successfully protected.
func (s *StdNetBind) SecureProtectSockets(protect func(int)error)error{
    s.mu.Lock()
    defer s.mu.Unlock()
    if protect==nil{return fmt.Errorf("missing socket protection")}
    count:=0
    for _,c:=range []*net.UDPConn{s.ipv4,s.ipv6}{
        if c==nil{continue}
        count++
        rc,err:=c.SyscallConn();if err!=nil{return err}
        var pe error
        if err=rc.Control(func(fd uintptr){pe=protect(int(fd))});err!=nil{return err}
        if pe!=nil{return pe}
    }
    if count==0{return fmt.Errorf("no native UDP sockets")}
    return nil
}
