from pathlib import Path
import re,sys
res=Path(sys.argv[1])
ns='xmlns:android="http://schemas.android.com/apk/res/android"'
# Two nested tunnel arches and the road tapering to the vanishing point.
outer='M18,77 V49 C18,2 90,2 90,49 V77 H78 V49 C78,18 30,18 30,49 V77 Z'
inner='M37,70 V49 C37,27 71,27 71,49 V70 H61 V49 C61,40 47,40 47,49 V70 Z'
road='M53,55 H55 L65,89 H43 Z'
def path(d,c):return f'<path android:fillColor="{c}" android:fillType="evenOdd" android:pathData="{d}"/>'
def vector(body,dp=108):return f'<vector {ns} android:width="{dp}dp" android:height="{dp}dp" android:viewportWidth="108" android:viewportHeight="108">{body}</vector>'
def write(rel,s):
    p=res/rel;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(s)
mark=path(outer,"#EFF6FF")+path(inner,"#51E6CF")+path(road,"#51E6CF")
mono="".join(path(d,"#FFFFFFFF") for d in (outer,inner,road))
write("drawable/tunnel_mark.xml",vector(mark,36))
# Android's adaptive safe zone is the central 66dp. Keep the mark within it.
def scaled(body,scale):
    return f'<group android:pivotX="54" android:pivotY="54" android:scaleX="{scale}" android:scaleY="{scale}">{body}</group>'
write("drawable/ic_launcher_foreground.xml",vector(scaled(mark,.74)))
write("drawable/ic_launcher_monochrome.xml",vector(scaled(mono,.74)))
write("values/ic_launcher_background.xml",'<resources><color name="ic_launcher_background">#102650</color></resources>')
for folder in res.glob("mipmap-*"):
    if not folder.is_dir():continue
    for name in ("ic_launcher.png","ic_launcher_round.png","ic_launcher.webp","ic_launcher_round.webp"):
        (folder/name).unlink(missing_ok=True)
for name in ("ic_launcher","ic_launcher_round"):
    bg='M0,0 H108 V108 H0 Z' if name=="ic_launcher" else 'M54,0 A54,54 0 1,1 54,108 A54,54 0 1,1 54,0 Z'
    write(f"mipmap-anydpi/{name}.xml",vector(path(bg,"#102650")+scaled(mark,.94),48))
    write(f"mipmap-anydpi-v26/{name}.xml",f'<adaptive-icon {ns}><background android:drawable="@color/ic_launcher_background"/><foreground android:drawable="@drawable/ic_launcher_foreground"/><monochrome android:drawable="@drawable/ic_launcher_monochrome"/></adaptive-icon>')
for f in res.glob("drawable*/ic_menu.png"):f.unlink()
for f in res.glob("drawable*/ic_menu.webp"):f.unlink()
write("drawable/ic_menu.xml",vector(mono,24))
