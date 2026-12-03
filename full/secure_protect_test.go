//go:build linux && !android

package conn

import (
    "fmt"
    "testing"
)
func TestSecureProtectSockets(t *testing.T){
    b:=NewStdNetBind().(*StdNetBind)
    if _,_,err:=b.Open(0);err!=nil{t.Fatal(err)}
    defer b.Close()
    calls:=0
    if err:=b.SecureProtectSockets(func(fd int)error{
        if fd<0{return fmt.Errorf("invalid fd")}
        calls++;return nil
    });err!=nil||calls<1{t.Fatalf("socket protection callback failed: %v",err)}
    if err:=b.SecureProtectSockets(func(int)error{return fmt.Errorf("denied")});err==nil{t.Fatal("protection denial ignored")}
}
