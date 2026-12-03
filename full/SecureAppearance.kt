package io.nekohasekai.sfa.secure

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

object SecureAppearance {
    private const val KEY="appearance"
    private fun prefs(c:Context)=c.getSharedPreferences("secure_appearance",Context.MODE_PRIVATE)
    fun mode(c:Context)=prefs(c).getString(KEY,"system")?.takeIf{it in listOf("system","light","dark")}?:"system"
    fun set(c:Context,v:String){require(v in listOf("system","light","dark"));prefs(c).edit().putString(KEY,v).apply()}
    fun isDark(c:Context)=when(mode(c)){"light"->false;"dark"->true;else->c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES}
    fun foreground(c:Context)=if(isDark(c))Color.WHITE else Color.rgb(16,35,55)
    fun background(c:Context)=if(isDark(c))Color.rgb(11,18,32) else Color.rgb(245,248,252)
    fun panel(c:Context)=if(isDark(c))Color.rgb(22,34,53) else Color.WHITE
    @Composable fun observe():String{
        val c=LocalContext.current
        var value by remember(c){mutableStateOf(mode(c))}
        DisposableEffect(c){
            val p=prefs(c);val l=SharedPreferences.OnSharedPreferenceChangeListener{_,k->if(k==KEY)value=mode(c)}
            p.registerOnSharedPreferenceChangeListener(l)
            onDispose{p.unregisterOnSharedPreferenceChangeListener(l)}
        }
        return value
    }
    @Composable fun dark():Boolean{
        val system=isSystemInDarkTheme()
        return when(observe()){"light"->false;"dark"->true;else->system}
    }
    @Composable fun Setting(){
        val c=LocalContext.current
        val selected=observe()
        var open by remember{mutableStateOf(false)}
        val labels=mapOf("system" to "Follow phone (automatic)","light" to "Light","dark" to "Dark")
        Card(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp)){
            ListItem(headlineContent={Text("Appearance")},supportingContent={Text(labels[selected].orEmpty())},
                trailingContent={TextButton(onClick={open=true}){Text("Change")}})
        }
        if(open)AlertDialog(onDismissRequest={open=false},title={Text("App theme")},text={
            Column{labels.forEach{(key,label)->Row{RadioButton(selected=key==selected,onClick={set(c,key);open=false});TextButton(onClick={set(c,key);open=false}){Text(label)}}}}
        },confirmButton={TextButton(onClick={open=false}){Text("Close")}})
    }
}
