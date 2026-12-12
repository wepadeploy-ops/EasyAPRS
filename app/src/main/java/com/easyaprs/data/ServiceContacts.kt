package com.easyaprs.data

/**
 * Well-known APRS message services ("bots"). They live on APRS-IS, so a reply needs an iGate in range
 * that passes your message to the internet and the answer back to RF. Most reply to "help".
 */
object ServiceContacts {
    /** The working APRS-to-SMS gateway (formerly SMSGTE). Message text: "@5551234567 message". */
    const val SMS_GATEWAY = "SMS"

    val defaults = listOf(
        service("WHO-IS", "Callsign lookup", "Send a callsign (e.g. N0CALL) to get the operator's name and location."),
        service("EMAIL-2", "Email gateway", "Send: someone@example.com Your message"),
        service(SMS_GATEWAY, "SMS gateway", "Send: @5551234567 Your message (to a mobile number). The number must be opted in at aprs.wiki."),
        service("ANSRVR", "Group announcements", "J GROUP to join, U GROUP to leave, CQ GROUP message to post to a group."),
        service("WXBOT", "Weather forecast", "Send a place (e.g. a city or ZIP code) for its forecast. Send HELP for options."),
        service("REPEAT", "Repeater finder", "Finds repeaters near your last beacon. Send HELP for band and mode options."),
        service("MPAD", "Multi-purpose bot", "Weather, satellite passes, sunrise/sunset and more. Send HELP for the command list."),
        service("WLNK-1", "Winlink gateway", "Needs a Winlink account. L lists mail, R1 reads message 1, SP address subject sends."),
    )

    /**
     * One-tap command buttons shown in a service's conversation. [text] goes into the message box;
     * when it ends with a space the user is expected to type the rest (a group, a place...).
     */
    data class QuickCommand(val label: String, val text: String)

    fun quickCommands(callsign: String): List<QuickCommand> = when (callsign.uppercase()) {
        "ANSRVR" -> listOf(
            QuickCommand("Post to group", "CQ "),
            QuickCommand("Join group", "J "),
            QuickCommand("Leave group", "U "),
            QuickCommand("Help", "HELP"),
        )
        "WXBOT", "REPEAT" -> listOf(QuickCommand("Help", "HELP"))
        "MPAD" -> listOf(QuickCommand("Weather here", "WX"), QuickCommand("Help", "HELP"))
        "WLNK-1" -> listOf(QuickCommand("List mail", "L"), QuickCommand("Read #", "R"))
        SMS_GATEWAY, "SMSGTE" -> listOf(QuickCommand("To number", "@"))
        else -> emptyList()
    }

    private fun service(call: String, name: String, howTo: String) =
        Contact(call, name = name, note = howTo, allSsids = false, notifyWhenHeard = false, isService = true)
}
