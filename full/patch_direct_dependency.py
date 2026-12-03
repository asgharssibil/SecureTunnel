from pathlib import Path
import shutil,sys
root=Path(sys.argv[1])
overlay=Path(__file__).parent
for name in ("secure_protect.go","secure_protect_test.go"):
    shutil.copy2(overlay/name,root/"conn"/name)
# Ownership contract for the duplicate passed to the official NativeTun helper.
p=root/"tun/tun_linux.go"
s=p.read_text()
a="func CreateUnmonitoredTUNFromFD(fd int) (Device, string, error) {"
assert s.count(a)==1
before,after=s.split(a,1)
old="if err != nil {\n\t\treturn nil, \"\", err\n\t}"
assert after.count(old)>=3
after=after.replace(old,"if err != nil {\n\t\t_ = unix.Close(fd)\n\t\treturn nil, \"\", err\n\t}",1)
i=after.index("file := os.NewFile")
prefix,tail=after[:i],after[i:]
assert tail.count(old)>=2
tail=tail.replace(old,"if err != nil {\n\t\t_ = file.Close()\n\t\treturn nil, \"\", err\n\t}",2)
p.write_text(before+a+prefix+tail)
