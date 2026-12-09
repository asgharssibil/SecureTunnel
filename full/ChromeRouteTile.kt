package io.nekohasekai.sfa.secure

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.os.Build
import android.widget.Toast
import androidx.annotation.RequiresApi
import kotlinx.coroutines.*

@RequiresApi(24)
class ChromeRouteTile:TileService(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var changing=false
    private var renderJob:Job?=null
    private fun render(){
        renderJob?.cancel()
        renderJob=scope.launch{
            val allowed=QuickRouting.tileEnabled(this@ChromeRouteTile)
            val route=if(allowed)QuickRouting.actual(this@ChromeRouteTile,QuickRouting.CHROME)else -1
            qsTile?.apply{
                label=if(!allowed)"Chrome route" else when(route){1->"Chrome VPN";0->"Chrome Direct";else->"Chrome route"}
                state=if(changing||route<0)Tile.STATE_UNAVAILABLE else if(route==1)Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                if(Build.VERSION.SDK_INT>=29)subtitle=if(!allowed)"Enable in SecureTunnel" else if(changing)"Applying…" else if(route<0)"Connect VPN first" else if(route==1)"Tap for direct" else "Tap for VPN"
                updateTile()
            }
        }
    }
    override fun onStartListening(){super.onStartListening();render()}
    override fun onClick(){
        if(isLocked)unlockAndRun{toggle()}else toggle()
    }
    private fun toggle(){
        if(changing||!QuickRouting.tileEnabled(this)){render();return}
        changing=true;render()
        scope.launch{
            try{
                val route=QuickRouting.actual(this@ChromeRouteTile,QuickRouting.CHROME)
                val message=if(route<0)"Connect VPN first" else QuickRouting.set(this@ChromeRouteTile,QuickRouting.CHROME,route==0)
                Toast.makeText(this@ChromeRouteTile,message,Toast.LENGTH_SHORT).show()
            }finally{changing=false;render()}
        }
    }
    override fun onDestroy(){scope.cancel();super.onDestroy()}
}
