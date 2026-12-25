package com.sukisu.nova.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellPermissionParserTest {

    @Test
    fun parsesStandardAndroidRuntimePermissions() {
        val dump = """
            Package [com.example.camera] (a1b2):
              requested permissions:
                android.permission.CAMERA
                android.permission.RECORD_AUDIO
                android.permission.READ_CONTACTS
              install permissions:
                android.permission.INTERNET: granted=true
              runtime permissions:
                android.permission.CAMERA: granted=true, flags=[ USER_SET ]
                android.permission.RECORD_AUDIO: granted=false, flags=[ USER_SENSITIVE_WHILE_IN_USE ]
                android.permission.READ_CONTACTS: granted=false, flags=[ USER_SET ]
        """.trimIndent()
        val states = ShellPermissionParser.parseGrantedStates(dump)
        assertEquals(true, states["android.permission.CAMERA"])
        assertEquals(false, states["android.permission.RECORD_AUDIO"])
        assertEquals(false, states["android.permission.READ_CONTACTS"])
        // Install-only permission must not leak into the runtime block once it was found.
        assertNull(states["android.permission.INTERNET"])
    }

    @Test
    fun prefersUserZeroSectionInMultiUserDump() {
        val dump = """
            Package [com.example.app] (c3d4):
              User 0: 
                runtime permissions:
                  android.permission.CAMERA: granted=true, flags=[ USER_SET ]
              User 10: 
                runtime permissions:
                  android.permission.CAMERA: granted=false, flags=[ ]
        """.trimIndent()
        val states = ShellPermissionParser.parseGrantedStates(dump)
        assertEquals(true, states["android.permission.CAMERA"])
    }

    @Test
    fun parsesHarmonyOsStyleSpacingAndIndentation() {
        val dump = """
            Package [com.example.app] (e5f6):
                runtime permissions:
                    android.permission.ACCESS_FINE_LOCATION : granted = true
                    android.permission.READ_SMS : granted=false
        """.trimIndent()
        val states = ShellPermissionParser.parseGrantedStates(dump)
        assertEquals(true, states["android.permission.ACCESS_FINE_LOCATION"])
        assertEquals(false, states["android.permission.READ_SMS"])
    }

    @Test
    fun fallsBackToAllEntriesWhenRuntimeBlockMissing() {
        val dump = """
            Package [com.example.app] (abcd):
              android.permission.CAMERA: granted=true, flags=[ USER_SET ]
              android.permission.RECORD_AUDIO: granted=false, flags=[ ]
        """.trimIndent()
        val states = ShellPermissionParser.parseGrantedStates(dump)
        assertTrue(states["android.permission.CAMERA"] == true)
        assertFalse(states["android.permission.RECORD_AUDIO"] == true)
        assertEquals(true, ShellPermissionParser.parsePermission(dump, "android.permission.CAMERA"))
        assertNull(ShellPermissionParser.parsePermission(dump, "android.permission.READ_SMS"))
    }

    @Test
    fun emptyOrUnrelatedDumpReturnsEmptyMap() {
        assertTrue(ShellPermissionParser.parseGrantedStates("").isEmpty())
        assertTrue(ShellPermissionParser.parseGrantedStates("Permission Denial: not allowed").isEmpty())
    }
}