package dev.gdk.bumblebee.snapshot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupChainTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_766_400_000_000L
    private val chain = "1a2b3c4d-5e6f-7a8b-9c0d-112233445566"

    @Test
    fun `the first save is a full pack, then add-ons`() {
        val none = BackupChain.State(null, null, 0, null)
        assertTrue(BackupChain.due(none, now, 0))
        assertEquals(BackupChain.Next.FULL, BackupChain.next(none, now, baseInFolder = false))
        val one = BackupChain.State(chain, now - 7 * day, 0, now - 7 * day)
        assertEquals(BackupChain.Next.ADDON, BackupChain.next(one, now, baseInFolder = true))
    }

    @Test
    fun `a fresh full pack after 90 days, 12 add-ons, or when the full pack left the folder`() {
        assertEquals(BackupChain.Next.FULL, BackupChain.next(BackupChain.State(chain, now - 90 * day, 3, now - day), now, true))
        assertEquals(BackupChain.Next.FULL, BackupChain.next(BackupChain.State(chain, now - 10 * day, 12, now - day), now, true))
        assertEquals(BackupChain.Next.FULL, BackupChain.next(BackupChain.State(chain, now - 10 * day, 1, now - day), now, false))
        assertEquals(BackupChain.Next.ADDON, BackupChain.next(BackupChain.State(chain, now - 89 * day, 11, now - day), now, true))
    }

    @Test
    fun `weekly, and only when something changed`() {
        val state = BackupChain.State(chain, now - 30 * day, 2, now - 7 * day)
        assertTrue(BackupChain.due(state, now, changesSinceLast = 3))
        assertFalse(BackupChain.due(state, now, changesSinceLast = 0))
        assertFalse(BackupChain.due(state.copy(lastAutoAt = now - 6 * day), now, changesSinceLast = 3))
    }

    @Test
    fun `names carry the kind, chain and time, and read back`() {
        val name = BackupChain.fileName(BackupChain.Next.FULL, chain, now)
        assertEquals("bumblebee-full-1a2b3c4d-20251222-1040.zip", name)
        val parsed = BackupChain.parse(name)!!
        assertTrue(parsed.full)
        assertEquals("1a2b3c4d", parsed.chain)
        assertNull(BackupChain.parse("bumblebee-backup-20261222.zip"))
        assertNull(BackupChain.parse("../bumblebee-full-1a2b3c4d-20261222-1040.zip"))
    }

    @Test
    fun `restore takes the newest full pack and its newest add-on`() {
        val names = listOf(
            "bumblebee-full-aaaaaaaa-20260901-0800.zip",
            "bumblebee-addon-aaaaaaaa-20260908-0800.zip",
            "bumblebee-full-bbbbbbbb-20261201-0800.zip",
            "bumblebee-addon-bbbbbbbb-20261208-0800.zip",
            "bumblebee-addon-bbbbbbbb-20261215-0800.zip",
            "holiday.jpg",
        )
        val pick = BackupChain.restoreFrom(names)!!
        assertEquals("bumblebee-full-bbbbbbbb-20261201-0800.zip", pick.full)
        assertEquals("bumblebee-addon-bbbbbbbb-20261215-0800.zip", pick.addOn)
        assertEquals(
            listOf(
                "bumblebee-full-aaaaaaaa-20260901-0800.zip",
                "bumblebee-addon-aaaaaaaa-20260908-0800.zip",
                "bumblebee-addon-bbbbbbbb-20261208-0800.zip",
            ),
            BackupChain.superseded(names),
        )
    }

    @Test
    fun `a full pack alone restores alone, and no full pack means nothing to restore`() {
        assertNull(BackupChain.restoreFrom(listOf("bumblebee-full-bbbbbbbb-20261201-0800.zip"))!!.addOn)
        assertNull(BackupChain.restoreFrom(listOf("bumblebee-addon-bbbbbbbb-20261208-0800.zip")))
        assertTrue(BackupChain.superseded(listOf("bumblebee-addon-bbbbbbbb-20261208-0800.zip")).isEmpty())
    }
}
