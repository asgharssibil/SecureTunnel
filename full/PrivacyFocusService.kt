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
            val snapshot = windows
            val focused=snapshot.filter{it.isFocused}
            val w=focused.singleOrNull()?:return@runCatching null
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@runCatching null
            // Typing can make the keyboard active without moving input focus.
            // Accept only a single active IME and the same uniquely focused app.
            // Never use the keyboard's package or grant a lease based on an event.
            val active = snapshot.singleOrNull { it.isActive } ?: return@runCatching null
            if (!w.isActive && active.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) return@runCatching null
            // Some devices return a null window root while activities resume.
            // Never use an unrelated active window or an event's package as proof.
            val root = w.root ?: rootInActiveWindow?.takeIf { w.isActive } ?: return@runCatching null
            if (w.id < 0 || root.windowId != w.id) return@runCatching null
            root.packageName?.toString()?.takeIf { it.isNotBlank() }
        }.getOrNull()
        PrivacyGuard.focusedWindow(pkg,running)
    }
    override fun onAccessibilityEvent(event:AccessibilityEvent?){
        if(!running)return
        // Do not keep trusting the previous app while the window tree changes.
        PrivacyGuard.beginWindowCheck()
        refresh()
    }
    override fun onInterrupt() {
        // Feedback interruption does not unbind the accessibility service.
        // Revoke immediately and require a new window sample before permitting traffic.
        if (!running) return
        PrivacyGuard.invalidateFocus(true)
        handler.removeCallbacks(heartbeat)
        handler.post(heartbeat)
    }
    override fun onUnbind(intent:android.content.Intent?):Boolean{
        stopDetection();return super.onUnbind(intent)
    }
    override fun onDestroy(){stopDetection();super.onDestroy()}
    private fun stopDetection(){
        running=false;handler.removeCallbacksAndMessages(null)
        PrivacyGuard.invalidateFocus(false)
    }
}
