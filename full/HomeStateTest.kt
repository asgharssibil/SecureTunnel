package io.nekohasekai.sfa.secure

import io.nekohasekai.sfa.constant.Status

// Standalone JVM test. This file is not bundled into the application.
fun main() {
    val bools = listOf(false, true)
    var cases = 0
    for (status in Status.entries) for (busy in bools) for (selected in bools) for (saved in bools) {
        val action = homeAction(status, busy, selected, saved)
        when {
            busy -> check(action == HomeAction.WAIT)
            status == Status.Started -> check(action == HomeAction.DISCONNECT)
            status != Status.Stopped -> check(action == HomeAction.WAIT)
            selected -> check(action == HomeAction.CONNECT)
            saved -> check(action == HomeAction.CHOOSE)
            else -> check(action == HomeAction.ADD)
        }
        cases++
    }
    for (status in Status.entries) for (busy in bools) for (guarded in bools)
        for (confirmed in bools) for (peer in bools) for (loading in bools) {
            val label = connectionTitle(status, busy, guarded, confirmed, peer, loading)
            check((label == "Connected") ==
                (status == Status.Started && !busy && confirmed && !peer && !loading))
            check((label == "Local guard active") == (status == Status.Stopped && guarded))
            cases++
        }
    for (page in HomePage.entries) {
        check(page.back().back() == HomePage.HOME)
        if (page != HomePage.HOME && page != HomePage.TOOLS) check(page.back() == HomePage.TOOLS)
        cases++
    }
    println("Passed $cases Home state cases")
}
