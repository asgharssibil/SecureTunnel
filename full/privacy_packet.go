// Copyright SecureTunnel contributors. GPL-3.0-or-later.
package secureprivacy

import (
 "encoding/binary"
 "net/netip"
)

// Flow is the local-to-remote TCP/UDP tuple. The OS owner lookup accepts only
// these protocols. Unattributable fragments and other protocols are denied.
type Flow struct {
 Protocol uint8
 Source, Destination netip.AddrPort
}

func ParsePacket(packet []byte, incoming bool) (Flow, bool) {
 var f Flow
 if len(packet)==0 { return f,false }
 var src,dst netip.Addr
 var offset,end int
 switch packet[0]>>4 {
 case 4:
  if len(packet)<20 {return f,false}
  offset=int(packet[0]&15)*4
  end=int(binary.BigEndian.Uint16(packet[2:4]))
  if offset<20 || end<offset || end>len(packet) || binary.BigEndian.Uint16(packet[6:8])&0x3fff!=0 {return f,false}
  src=netip.AddrFrom4([4]byte(packet[12:16]))
  dst=netip.AddrFrom4([4]byte(packet[16:20]))
  f.Protocol=packet[9]
 case 6:
  if len(packet)<40 {return f,false}
  end=40+int(binary.BigEndian.Uint16(packet[4:6]))
  if end<=40 || end>len(packet) {return f,false}
  src=netip.AddrFrom16([16]byte(packet[8:24]))
  dst=netip.AddrFrom16([16]byte(packet[24:40]))
  f.Protocol=packet[6];offset=40
  for i:=0;i<8;i++ {
   // Hop-by-hop and destination options are parseable. Routing headers,
   // fragments, ESP, AH and unknown protocols are deliberately not passed.
   if f.Protocol!=0 && f.Protocol!=60 {break}
   if offset+2>end {return f,false}
   n:=(int(packet[offset+1])+1)*8
   f.Protocol=packet[offset];offset+=n
   if offset>end {return f,false}
  }
 default:return f,false
 }
 switch f.Protocol {
 case 6:
  if offset+20>end {return f,false}
  h:=int(packet[offset+12]>>4)*4
  if h<20||offset+h>end {return f,false}
 case 17:
  if offset+8>end {return f,false}
  n:=int(binary.BigEndian.Uint16(packet[offset+4:offset+6]))
  if n<8||offset+n!=end {return f,false}
 default:return f,false
 }
 a:=netip.AddrPortFrom(src.Unmap(),binary.BigEndian.Uint16(packet[offset:offset+2]))
 b:=netip.AddrPortFrom(dst.Unmap(),binary.BigEndian.Uint16(packet[offset+2:offset+4]))
 if a.Port()==0||b.Port()==0 {return f,false}
 if incoming {a,b=b,a}
 f.Source,f.Destination=a,b
 return f,true
}
