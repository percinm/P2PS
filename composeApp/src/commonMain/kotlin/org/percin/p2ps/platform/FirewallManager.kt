package org.percin.p2ps.platform

/** Checks if the required firewall rules are already installed. Always true on non-Windows platforms. */
expect suspend fun isFirewallRuleInstalled(): Boolean

/** Prompts the OS for UAC/Admin elevation to install the rules if needed. */
expect fun installFirewallRules()
