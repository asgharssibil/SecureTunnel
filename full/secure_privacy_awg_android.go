//go:build android

package libbox

import(
 "io"
 awgtun "github.com/amnezia-vpn/amneziawg-go/v3/tun"
 "github.com/sagernet/sing-box/common/secureprivacy"
)
type privacyAWGDevice struct{awgtun.Device;gate *secureprivacy.Gate}
func securePrivacyAWG(t awgtun.Device)awgtun.Device{
 gate:=secureprivacy.Acquire()
 if gate==nil{return t}
 return &privacyAWGDevice{Device:t,gate:gate}
}
func(t *privacyAWGDevice) Read(bufs [][]byte,sizes []int,offset int)(int,error){
 for{
  n,err:=t.Device.Read(bufs,sizes,offset)
  kept:=0
  for i:=0;i<n;i++{
   size:=sizes[i]
   if size<=0||offset<0||offset+size>len(bufs[i])||!t.gate.Allow(bufs[i][offset:offset+size],false){continue}
   if kept!=i{copy(bufs[kept][offset:],bufs[i][offset:offset+size])}
   sizes[kept]=size;kept++
  }
  if kept>0||err!=nil{return kept,err}
 }
}
func(t *privacyAWGDevice) Write(bufs [][]byte,offset int)(int,error){
 allowed:=make([][]byte,0,len(bufs))
 for _,b:=range bufs{if offset>=0&&offset<len(b)&&t.gate.Allow(b[offset:],true){allowed=append(allowed,b)}}
 if len(allowed)==0{return len(bufs),nil}
 n,err:=t.Device.Write(allowed,offset)
 if err!=nil{return 0,err}
 if n!=len(allowed){return 0,io.ErrShortWrite}
 return len(bufs),nil
}
func(t *privacyAWGDevice) Close()error{t.gate.Close();return t.Device.Close()}
