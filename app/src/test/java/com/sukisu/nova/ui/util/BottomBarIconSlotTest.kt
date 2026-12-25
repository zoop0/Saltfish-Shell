package com.sukisu.nova.ui.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BottomBarIconSlotTest {
    @Test
    fun canonicalKeysAreStable() {
        assertEquals("home", BottomBarIconSlot.fromKey("home")?.key)
        assertEquals("superuser", BottomBarIconSlot.fromKey("superuser")?.key)
        assertEquals("module", BottomBarIconSlot.fromKey("module")?.key)
        assertEquals("setting", BottomBarIconSlot.fromKey("setting")?.key)
    }

    @Test
    fun legacyThemePackageAliasesMapToCanonicalSlots() {
        assertEquals(BottomBarIconSlot.SuperUser, BottomBarIconSlot.fromKey("shell"))
        assertEquals(BottomBarIconSlot.Module, BottomBarIconSlot.fromKey("status"))
        assertEquals("superuser", BottomBarIconSlot.fromKey("shell")?.key)
        assertEquals("module", BottomBarIconSlot.fromKey("status")?.key)
        assertNull(BottomBarIconSlot.fromKey("unknown"))
    }
}