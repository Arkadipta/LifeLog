package com.lifelog.app.ui.events

import org.junit.Assert.assertEquals
import org.junit.Test

class ArchivedMessageTest {

    @Test fun `no reminders are not mentioned`() {
        assertEquals("“Blood Pressure” archived", archivedMessage("Blood Pressure", 0))
    }

    @Test fun `one reminder is singular`() {
        assertEquals("“Blood Pressure” archived · 1 reminder turned off", archivedMessage("Blood Pressure", 1))
    }

    @Test fun `several reminders are counted`() {
        assertEquals("“Blood Pressure” archived · 2 reminders turned off", archivedMessage("Blood Pressure", 2))
    }
}
