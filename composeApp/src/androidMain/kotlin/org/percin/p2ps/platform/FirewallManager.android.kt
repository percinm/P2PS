package org.percin.p2ps.platform

actual suspend fun isFirewallRuleInstalled(): Boolean = true
actual fun installFirewallRules() {}
