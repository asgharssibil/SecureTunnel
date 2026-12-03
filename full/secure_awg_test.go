package wireguard
import (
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
