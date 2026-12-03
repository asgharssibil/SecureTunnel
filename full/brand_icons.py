from pathlib import Path
import re,sys
res=Path(sys.argv[1])
ns='xmlns:android="http://schemas.android.com/apk/res/android"'
shield='M54,20 L86,32 L86,55 C86,72 72,84 54,92 C36,84 22,72 22,55 L22,32 Z M54,27 L29,37 L29,55 C29,68 40,78 54,85 C68,78 79,68 79,55 L79,37 Z'
ribbon='M72,37 C59,33 38,39 38,50 C38,56 47,59 56,60 C66,62 65,65 58,68 C51,71 43,71 35,68 L32,77 C44,81 59,80 69,73 C78,67 76,58 67,55 L51,51 C47,50 49,47 54,45 C60,43 66,44 70,45 Z'
orbit='M25,62 C12,73 17,82 34,78 C48,75 69,62 83,50 C94,40 96,33 86,33 C80,33 76,35 71,37 L75,42 L90,39 L84,53 L80,47 C69,58 48,70 32,74 C24,76 21,73 29,65 Z'
def path(d,c):return f'<path android:fillColor="{c}" android:fillType="evenOdd" android:pathData="{d}"/>'
def vector(body,dp=108):return f'<vector {ns} android:width="{dp}dp" android:height="{dp}dp" android:viewportWidth="108" android:viewportHeight="108">{body}</vector>'
def write(rel,s):
    p=res/rel;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(s)
mark=path(shield,"#06436B")+path(ribbon,"#073E60")+path(orbit,"#28CC6B")
mono=path(shield,"#FFFFFFFF")+path(ribbon,"#FFFFFFFF")+path(orbit,"#FFFFFFFF")
# Android's adaptive safe zone is the central 66dp. Keep the mark within it.
def scaled(body,scale):
    return f'<group android:pivotX="54" android:pivotY="54" android:scaleX="{scale}" android:scaleY="{scale}">{body}</group>'
write("drawable/ic_launcher_foreground.xml",vector(scaled(mark,.76)))
write("drawable/ic_launcher_monochrome.xml",vector(scaled(mono,.76)))
write("values/ic_launcher_background.xml",'<resources><color name="ic_launcher_background">#F1F6FC</color></resources>')
for folder in res.glob("mipmap-*"):
    if not folder.is_dir():continue
    for name in ("ic_launcher.png","ic_launcher_round.png","ic_launcher.webp","ic_launcher_round.webp"):
        (folder/name).unlink(missing_ok=True)
for name in ("ic_launcher","ic_launcher_round"):
    bg='M0,0 H108 V108 H0 Z' if name=="ic_launcher" else 'M54,0 A54,54 0 1,1 54,108 A54,54 0 1,1 54,0 Z'
    write(f"mipmap-anydpi/{name}.xml",vector(path(bg,"#F1F6FC")+scaled(mark,.94),48))
    write(f"mipmap-anydpi-v26/{name}.xml",f'<adaptive-icon {ns}><background android:drawable="@color/ic_launcher_background"/><foreground android:drawable="@drawable/ic_launcher_foreground"/><monochrome android:drawable="@drawable/ic_launcher_monochrome"/></adaptive-icon>')
for f in res.glob("drawable*/ic_menu.png"):f.unlink()
for f in res.glob("drawable*/ic_menu.webp"):f.unlink()
write("drawable/ic_menu.xml",vector(mono,24))
