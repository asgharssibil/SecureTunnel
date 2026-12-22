package io.nekohasekai.sfa.secure

import io.nekohasekai.sfa.constant.Status

internal enum class HomePage(val title: String) {
    HOME("SecureTunnel"), TOOLS("Tools"), PROTECTION("VPN protection"),
    CHROME("Chrome routing"), DETAILS("Connection details");

    fun back() = when (this) {
        HOME, TOOLS -> HOME
        else -> TOOLS
    }
}

internal enum class HomeAction(val label: String) {
    ADD("Add profile"), CHOOSE("Choose profile"), CONNECT("Connect"),
    DISCONNECT("Disconnect"), WAIT("Please wait")
}

// Stopping a running service must never depend on profile metadata.
internal fun homeAction(status: Status, busy: Boolean, hasSelection: Boolean, hasProfiles: Boolean): HomeAction =
    when {
        busy || status == Status.Starting || status == Status.Stopping -> HomeAction.WAIT
        status == Status.Started -> HomeAction.DISCONNECT
        hasSelection -> HomeAction.CONNECT
        hasProfiles -> HomeAction.CHOOSE
        else -> HomeAction.ADD
    }

internal fun connectionTitle(
    status: Status, busy: Boolean, guarded: Boolean, confirmed: Boolean,
    waitingForPeer: Boolean, loadingGroup: Boolean
): String = when (status) {
    Status.Starting -> "Connecting…"
    Status.Stopping -> "Disconnecting…"
    Status.Stopped -> if (guarded) "Local guard active" else "Disconnected"
    Status.Started -> when {
        busy -> "Applying changes…"
        !confirmed -> "VPN active · profile unconfirmed"
        waitingForPeer -> "Waiting for VPN peer"
        loadingGroup -> "VPN active · loading servers"
        else -> "Connected"
    }
}
