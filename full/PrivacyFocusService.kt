package io.nekohasekai.sfa.secure

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Explicitly enabled by the user. Uses only the focused window's package
 * identity, never text, input, notifications, or accessibility actions.
 * System UI, Recents, split-screen ambiguity, secure/unknown windows and
 * the lock screen revoke the foreground lease.
 */
class PrivacyFocusService:AccessibilityService(){
    private val handler=Handler(Looper.getMainLooper())
    private var running=false
    private val heartbeat=object:Runnable{
        override fun run(){
            if(!running)return
            refresh()
            handler.postDelayed(this,if(PrivacyGuard.detectorActive())180L else 1000L)
        }
    }
    override fun onServiceConnected(){
        super.onServiceConnected()
        running=true
        PrivacyGuard.invalidateFocus(true)
        handler.removeCallbacks(heartbeat);handler.post(heartbeat)
    }
    private fun refresh(){
        val pkg=runCatching{
            val power=getSystemService(PowerManager::class.java)
            val keyguard=getSystemService(KeyguardManager::class.java)
            if(!power.isInteractive||keyguard.isKeyguardLocked)return@runCatching null
            val focused=windows.filter{it.isFocused}
            val w=focused.singleOrNull()?:return@runCatching null
            if(!w.isActive||w.type!=AccessibilityWindowInfo.TYPE_APPLICATION)return@runCatching null
            w.root?.packageName?.toString()?.takeIf{it.isNotBlank()}
        }.getOrNull()
        PrivacyGuard.focusedWindow(pkg,running)
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?){
        if(!running)return
        // Do not keep trusting the previous app while the window tree changes.
        PrivacyGuard.invalidateFocus(true)
        refresh()
    }
    override fun onInterrupt(){stopDetection()}
    override fun onUnbind(intent:android.content.Intent?):Boolean{
        stopDetection();return super.onUnbind(intent)
    }
    override fun onDestroy(){stopDetection();super.onDestroy()}
    private fun stopDetection(){
        running=false;handler.removeCallbacksAndMessages(null)
        PrivacyGuard.invalidateFocus(false)
    }
}
