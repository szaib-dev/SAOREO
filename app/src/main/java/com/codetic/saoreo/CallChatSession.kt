package com.codetic.saoreo

internal fun validCallChatSession(value: String): Boolean =
    value.length in 16..64 && value.all { it in 'a'..'f' || it in '0'..'9' || it == '-' }

internal fun messagesForCall(messages: List<PairedMessage>, session: String?): List<PairedMessage> =
    if (session == null) messages else messages.filter { it.callSession == session }
