package io.nekohasekai.sfa.secure

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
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
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val heartbeat = Runnable { sample() }
    private val changed: () -> Unit = {
        handler.removeCallbacks(heartbeat)
        handler.post(heartbeat)
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!running) return
            handler.removeCallbacks(heartbeat)
            PrivacyGuard.invalidateFocus(true)
            if (intent.action != Intent.ACTION_SCREEN_OFF) sample()
        }
    }
    override fun onServiceConnected(){
        super.onServiceConnected()
        if (!running) ContextCompat.registerReceiver(this, screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        running=true
        PrivacyGuard.invalidateFocus(true)
        PrivacyGuard.refreshSession = changed
        changed()
    }
    // Window events always revalidate immediately. Only renew an active
    // foreground lease frequently. Sleep until a broadcast or session change
    // when locked, screen off, disconnected or using screen-only rules.
    private fun sample() {
        handler.removeCallbacks(heartbeat)
        if (!running) return
        if (!PrivacyGuard.detectorActive() || !power.isInteractive || keyguard.isKeyguardLocked) {
            PrivacyGuard.focusedWindow(null,true)
            return
        }
        refresh()
        handler.postDelayed(heartbeat, if (PrivacyGuard.needsRenewal()) 240L else 1800L)
    }
    private fun refresh(){
        val pkg=runCatching{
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
        if (!PrivacyGuard.detectorActive()) return
        PrivacyGuard.beginWindowCheck()
        sample()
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
        if (!running) return
        running=false
        if (PrivacyGuard.refreshSession === changed) PrivacyGuard.refreshSession = null
        unregisterReceiver(screen)
        handler.removeCallbacksAndMessages(null)
        PrivacyGuard.invalidateFocus(false)
    }
}
